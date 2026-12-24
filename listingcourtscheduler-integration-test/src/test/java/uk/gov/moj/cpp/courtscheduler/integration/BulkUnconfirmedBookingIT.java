package uk.gov.moj.cpp.courtscheduler.integration;

import static java.util.concurrent.TimeUnit.SECONDS;
import static java.util.stream.Collectors.toSet;
import static jakarta.ws.rs.core.Response.Status.ACCEPTED;
import static jakarta.ws.rs.core.Response.Status.BAD_REQUEST;
import static jakarta.ws.rs.core.Response.Status.FORBIDDEN;
import static jakarta.ws.rs.core.Response.Status.INTERNAL_SERVER_ERROR;
import static jakarta.ws.rs.core.Response.Status.NOT_ACCEPTABLE;
import static jakarta.ws.rs.core.Response.Status.OK;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import uk.gov.moj.cpp.courtscheduler.persist.entity.AllocatedListing;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import jakarta.ws.rs.core.Response;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

/**
 * CRA-468: {@code POST /unconfirmedBookings/bulk} against the running app and its
 * database. Every test uses a fresh session and random request ids: cleanDb does not truncate
 * bulk_reservation_request. Capacity is counted from allocated_listings, as the app counts it.
 */
class BulkUnconfirmedBookingIT extends AbstractIT {

    private static final String BULK_PATH = "/unconfirmedBookings/bulk";
    private static final String BULK_MT = "application/vnd.courtscheduler.create.unconfirmed.bookings.bulk+json";
    private static final String BULK_RESPONSE_MT = "application/vnd.courtscheduler.create.unconfirmed.bookings.bulk.response+json";
    private static final String STATUS_PATH = "/unconfirmedBooking/status";
    private static final String STATUS_MT = "application/vnd.courtscheduler.query.booking.status+json";
    private static final String RELEASE_PATH = "/unconfirmedBooking/release";
    private static final String RELEASE_MT = "application/vnd.courtscheduler.release.unconfirmed.bookings+json";
    private static final String BOOKING_IDS = "bookingIds";
    private static final String BOOKINGS = "bookings";
    private static final String STATUS = "status";
    private static final String ERROR = "error";
    private static final String SESSION_FULL = "SESSION_FULL";
    private static final String SESSION_NOT_AVAILABLE = "SESSION_NOT_AVAILABLE";
    private static final String UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final int UNPROCESSABLE = 422;
    // CRA-468: in no group, stubbed in wiremock/mappings/identity-denied-user.json
    private static final UUID DENIED_USER_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    // CRA-468: the idempotency rows of one request id
    private static final String REQUEST_ROWS = "SELECT count(*) FROM bulk_reservation_request WHERE request_id = ?";
    // CRA-468: time-of-day suffix appended to a session date
    private static final String START_10AM = "T10:00:00.000Z";

    // I1 (AC1, AC7 status, AC10)
    @Test
    void asksFor50WhenThereAre60_andGets50DistinctIds_eachHoldingOneSlot() throws SQLException {
        final CourtSchedule session = slotSession(60, false);

        final List<String> ids = granted(bulk(newRequestId(), session, 50));

        assertThat(ids, hasSize(50));
        assertThat(new HashSet<>(ids), hasSize(50));
        ids.forEach(id -> assertTrue(id.matches(UUID_PATTERN), id));
        assertThat(slotsLeft(session), is(10));
        ids.forEach(id -> assertThat(holdsOf(id), hasSize(1)));

        final JSONArray statuses = bookingStatuses(ids);
        assertThat(statuses.length(), is(50));
        for (int i = 0; i < statuses.length(); i++) {
            assertThat(statuses.getJSONObject(i).getString(STATUS), is("RESERVED"));
            assertThat(statuses.getJSONObject(i).getBoolean("safeToShare"), is(true));
        }
    }

    // I2 (AC2)
    @Test
    void asksFor50WhenThereAre30_andGetsThe30ThatAreLeft() throws SQLException {
        final CourtSchedule session = slotSession(30, false);

        assertThat(granted(bulk(newRequestId(), session, 50)), hasSize(30));
        assertThat(slotsLeft(session), is(0));
    }

    // I3 (AC3): a refusal holds nothing and is not remembered
    @Test
    void aFullSessionIsRefused_andTheRefusedRequestCanBeReplayedOnceThereIsRoom() throws SQLException {
        final CourtSchedule session = slotSession(5, false);
        final List<String> first = granted(bulk(newRequestId(), session, 5));
        assertThat(slotsLeft(session), is(0));

        final String refusedId = newRequestId();
        assertRefused(bulk(refusedId, session, 2), SESSION_FULL);
        assertThat(slotsLeft(session), is(0));
        assertThat(rowsOn(session), is(5));

        assertThat(release(first.subList(0, 1)).getStatus(), is(ACCEPTED.getStatusCode()));

        assertThat(granted(bulk(refusedId, session, 2)), hasSize(1));
        assertThat(slotsLeft(session), is(0));
    }

    // I4 (AC4)
    @Test
    void aReplayAnswersTheSameIdsInTheSameOrder_evenAfterSomeWereReleased() throws SQLException {
        final CourtSchedule session = slotSession(10, false);
        final String requestId = newRequestId();
        final List<String> ids = granted(bulk(requestId, session, 3));
        assertThat(slotsLeft(session), is(7));

        assertThat(granted(bulk(requestId, session, 3)), is(ids));
        assertThat(slotsLeft(session), is(7));

        assertThat(release(ids.subList(0, 2)).getStatus(), is(ACCEPTED.getStatusCode()));
        assertThat(slotsLeft(session), is(9));
        assertThat(granted(bulk(requestId, session, 3)), is(ids));
        assertThat("a replay holds nothing again", slotsLeft(session), is(9));

        try (Response sameInstant = postCommand(BULK_PATH, BULK_MT, SYSTEM_USER_ID,
                body(requestId, session.getCourtScheduleId(), session.getSessionDate() + "T10:00Z", null, 3))) {
            assertThat(granted(sameInstant), is(ids));
        }
    }

    // CRA-468: a first call (not a replay) with other ISO-8601 forms of a start time on the session's date
    @Test
    void nonCanonicalStartTimesOnTheSessionsDateAreGrantedAsOrdinaryHolds() throws SQLException {
        final CourtSchedule session = slotSession(10, false);
        final List<String> ids = new ArrayList<>();
        for (final String start : List.of(session.getSessionDate() + "T10:00Z", session.getSessionDate() + "T11:00:00+01:00")) {
            final List<String> granted = granted(postCommand(BULK_PATH, BULK_MT, SYSTEM_USER_ID,
                    body(newRequestId(), session.getCourtScheduleId(), start, null, 2)));
            assertThat(start, granted, hasSize(2));
            ids.addAll(granted);
        }

        assertThat(slotsLeft(session), is(6));
        ids.forEach(id -> assertThat(holdsOf(id), hasSize(1)));
        final JSONArray statuses = bookingStatuses(ids);
        assertThat(statuses.length(), is(4));
        for (int i = 0; i < statuses.length(); i++) {
            assertThat(statuses.getJSONObject(i).getString(STATUS), is("RESERVED"));
        }
    }

    // I5 (AC5)
    @Test
    void theSameRequestIdWithAnotherBodyIsRefused_andHoldsNothing() throws SQLException {
        final CourtSchedule session = slotSession(10, false);
        final CourtSchedule other = slotSession(10, false);
        final String requestId = newRequestId();
        granted(bulk(requestId, session, 3));

        assertRefused(bulk(requestId, session, 4), "REQUEST_ID_REUSED");
        assertRefused(bulk(requestId, other, 3), "REQUEST_ID_REUSED");

        assertThat(slotsLeft(session), is(7));
        assertThat(slotsLeft(other), is(10));
    }

    // I6 (AC6): bulk against bulk on one session never exceeds max_slot
    @Test
    void twoConcurrentRequestsNeverHoldMoreThanTheSessionHas() throws Exception {
        // CRA-468: try-with-resources closes the pool; shutdownNow still interrupts a stuck call first
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            try {
                for (int round = 0; round < 5; round++) {
                    final CourtSchedule session = slotSession(40, false);
                    final List<List<String>> both = race(threads,
                            () -> bulk(newRequestId(), session, 30), () -> bulk(newRequestId(), session, 30));

                    assertThat(List.of(both.get(0).size(), both.get(1).size()), containsInAnyOrder(10, 30));
                    final Set<String> all = Stream.concat(both.get(0).stream(), both.get(1).stream()).collect(toSet());
                    assertThat(all, hasSize(40));
                    assertThat(slotsLeft(session), is(0));
                }
            } finally {
                threads.shutdownNow();
            }
        }
    }

    // I6c (CRA-468): single reserves racing a bulk one on one session never exceed max_slot. Both
    // paths take the same session hold lock, so every hold is counted after the previous commit.
    @Test
    void singleAndBulkRequestsRacingOnOneSessionNeverHoldMoreThanTheSessionHas() throws Exception {
        final int maxSlots = 10;
        final int singles = 6;
        // CRA-468: try-with-resources closes the pool; shutdownNow still interrupts a stuck call first
        try (ExecutorService threads = Executors.newFixedThreadPool(singles + 1)) {
            try {
                for (int round = 0; round < 5; round++) {
                    final CourtSchedule session = slotSession(maxSlots, false);

                    assertThat(raceSinglesAgainstABulk(threads, session, maxSlots, singles), is(maxSlots));
                    assertThat(rowsOn(session), is(maxSlots));
                    assertThat(slotsLeft(session), is(0));
                }
            } finally {
                threads.shutdownNow();
            }
        }
    }

    /**
     * CRA-468: one I6c round. A bulk call for {@code slots} and {@code singles} single reserves on
     * one session are released together; answers how many slots they hold between them. Every
     * refused single reserve must be a 422.
     */
    private int raceSinglesAgainstABulk(final ExecutorService threads, final CourtSchedule session, final int slots,
                                        final int singles) throws Exception {
        final CountDownLatch start = new CountDownLatch(1);
        final Future<Response> bulkCall = threads.submit(() -> {
            start.await();
            return bulk(newRequestId(), session, slots);
        });
        final List<Future<Response>> singleCalls = new ArrayList<>();
        for (int i = 0; i < singles; i++) {
            singleCalls.add(threads.submit(() -> {
                start.await();
                return single(session);
            }));
        }
        start.countDown();

        int held;
        try (Response bulkResponse = bulkCall.get(30, SECONDS)) {
            held = granted(bulkResponse).size();
        }
        for (final Future<Response> call : singleCalls) {
            try (Response response = call.get(30, SECONDS)) {
                final String body = response.readEntity(String.class);
                if (response.getStatus() == OK.getStatusCode()) {
                    held++;
                } else {
                    assertThat("a refused single reserve must be a 422: " + body, response.getStatus(), is(UNPROCESSABLE));
                }
            }
        }
        return held;
    }

    // I6b (AC4): a concurrent replay waits for the first call and answers its ids
    @Test
    void twoConcurrentCallsWithTheSameRequestIdHoldOnce() throws Exception {
        // CRA-468: try-with-resources closes the pool; shutdownNow still interrupts a stuck call first
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            try {
                final CourtSchedule session = slotSession(20, false);
                final String requestId = newRequestId();
                final List<List<String>> both = race(threads,
                        () -> bulk(requestId, session, 5), () -> bulk(requestId, session, 5));

                assertThat(both.get(0), hasSize(5));
                assertThat(both.get(1), is(both.get(0)));
                assertThat(slotsLeft(session), is(15));
            } finally {
                threads.shutdownNow();
            }
        }
    }

    // I7 (AC7): re-hold at share, release and confirm work on each bulk id
    @Test
    void eachBulkIdIsAnOrdinaryHold_forReHoldReleaseAndConfirm() throws Exception {
        final CourtSchedule session = slotSession(5, false);
        final List<String> ids = granted(bulk(newRequestId(), session, 3));
        final String reHeld = ids.get(0);
        final String released = ids.get(1);
        final String confirmed = ids.get(2);

        expireAndPurge(reHeld);
        final JSONObject rebooked = bookingStatusReservingIfExpired(reHeld);
        assertThat(rebooked.getString(STATUS), is("REBOOKED"));
        assertThat(rebooked.getBoolean("safeToShare"), is(true));
        assertThat(holdsOf(reHeld), hasSize(1));

        final int before = slotsLeft(session);
        assertThat(release(List.of(released)).getStatus(), is(ACCEPTED.getStatusCode()));
        assertThat(bookingStatuses(List.of(released)).getJSONObject(0).getString(STATUS), is("RELEASED"));
        assertThat(slotsLeft(session), is(before + 1));

        final String hearingId = UUID.randomUUID().toString();
        try (Response listed = postCommand("/hearings", "application/vnd.courtscheduler.list.hearings-in-sessions+json",
                SYSTEM_USER_ID, listHearingsPayload(hearingId, confirmed, session))) {
            assertThat(listed.readEntity(String.class), listed.getStatus(), is(OK.getStatusCode()));
        }
        assertThat(bookingStatuses(List.of(confirmed)).getJSONObject(0).getString(STATUS), is("SHARED"));
        assertThat(holdsOf(confirmed), hasSize(0));
        final List<AllocatedListing> booked = databaseReader.allocatedListings().stream()
                .filter(row -> hearingId.equals(row.getHearingId()))
                .toList();
        assertThat(booked, hasSize(1));
        assertThat(booked.get(0).getBookingId(), is(confirmed));
        assertThat(booked.get(0).getExpiresAt(), is(nullValue()));
    }

    // I8 (AC8): a bad body holds nothing; an unknown or inactive session is not SESSION_FULL
    @Test
    void badRequestsHoldNothing_andUnknownOrInactiveSessionsAreNotAvailable() throws SQLException {
        final CourtSchedule session = slotSession(10, false);
        final String cs = "\"courtScheduleId\":\"" + session.getCourtScheduleId() + "\",";
        final String start = "\"hearingStartTime\":\"" + session.getSessionDate() + START_10AM + "\",";
        final String rid = "\"requestId\":\"" + newRequestId() + "\",";
        for (final String bad : List.of(
                "{" + rid + cs + start.replace(",", "") + "}",
                "{" + rid + cs + start + "\"numberOfSlots\":0}",
                "{" + rid + cs + start + "\"numberOfSlots\":-1}",
                "{" + rid + cs + start + "\"numberOfSlots\":1.5}",
                "{" + rid + cs + start + "\"duration\":1.5,\"numberOfSlots\":1}",
                "{" + cs + start + "\"numberOfSlots\":1}",
                "{\"requestId\":\"r\\u0000x\"," + cs + start + "\"numberOfSlots\":1}",
                "{" + rid + start + "\"numberOfSlots\":1}")) {
            try (Response response = postCommand(BULK_PATH, BULK_MT, SYSTEM_USER_ID, bad)) {
                assertThat(bad, response.getStatus(), is(BAD_REQUEST.getStatusCode()));
                assertTrue(jsonOf(response).has(ERROR));
            }
        }
        assertThat(slotsLeft(session), is(10));

        try (Response unknown = postCommand(BULK_PATH, BULK_MT, SYSTEM_USER_ID,
                body(newRequestId(), UUID.randomUUID().toString(), session.getSessionDate() + START_10AM, null, 1))) {
            assertRefused(unknown, SESSION_NOT_AVAILABLE);
        }

        deactivate(session);
        assertRefused(bulk(newRequestId(), session, 1), SESSION_NOT_AVAILABLE);
        assertThat(slotsLeft(session), is(10));
    }

    // I9: overbookable, duration-based and AM/PM split sessions
    @Test
    void overbookableAndDurationBasedSessions_andSplitSessionsAreNotSupported() throws SQLException {
        final CourtSchedule overbookable = slotSession(5, true);
        assertThat(granted(bulk(newRequestId(), overbookable, 10)), hasSize(10));

        final CourtSchedule durationBased = durationSession(false);
        final List<String> ids = granted(postCommand(BULK_PATH, BULK_MT, SYSTEM_USER_ID, body(newRequestId(),
                durationBased.getCourtScheduleId(), durationBased.getSessionDate() + START_10AM, 60, 10)));
        assertThat(ids, hasSize(6));
        assertThat(databaseReader.minutesLeft(durationBased.getCourtScheduleId()), is(0));

        final CourtSchedule split = durationSession(true);
        final String requestId = newRequestId();
        final String splitBody = body(requestId, split.getCourtScheduleId(), split.getSessionDate() + START_10AM, 60, 2);
        assertRefused(postCommand(BULK_PATH, BULK_MT, SYSTEM_USER_ID, splitBody), "SESSION_NOT_SUPPORTED");
        assertThat(rowsOn(split), is(0));
        assertRefused(postCommand(BULK_PATH, BULK_MT, SYSTEM_USER_ID, splitBody), "SESSION_NOT_SUPPORTED");
    }

    // I10 (AC10): the wire shape on the running app, whatever the Accept
    @Test
    void neverAnswers406_andTheBodiesHaveTheDocumentedShape() throws SQLException {
        final CourtSchedule session = slotSession(20, false);
        final String bad = body(newRequestId(), session.getCourtScheduleId(), session.getSessionDate() + START_10AM, null, 0);
        for (final String accept : new String[] {BULK_RESPONSE_MT, "application/json", null}) {
            try (Response ok = send(bulkBody(newRequestId(), session, 2), accept)) {
                assertThat(ok.getStatus(), is(OK.getStatusCode()));
                final JSONObject okBody = jsonOf(ok);
                assertTrue(okBody.has("_metadata"));
                final List<String> ids = idsOf(okBody);
                assertThat(Set.copyOf(ids), hasSize(2));
                ids.forEach(id -> assertTrue(id.matches(UUID_PATTERN), id));
            }

            try (Response badRequest = send(bad, accept)) {
                assertThat(badRequest.getStatus(), is(not(NOT_ACCEPTABLE.getStatusCode())));
                assertThat(badRequest.getStatus(), is(BAD_REQUEST.getStatusCode()));
                assertThat(jsonOf(badRequest).keySet(), is(Set.of(ERROR)));
            }

            try (Response refused = send(body(newRequestId(), UUID.randomUUID().toString(),
                    session.getSessionDate() + START_10AM, null, 1), accept)) {
                assertThat(refused.getStatus(), is(UNPROCESSABLE));
                final JSONObject refusedBody = jsonOf(refused);
                assertThat(refusedBody.keySet(), is(Set.of(ERROR)));
                assertThat(refusedBody.getString(ERROR), is(SESSION_NOT_AVAILABLE));
            }
        }
    }

    // I11b (AC9): a caller outside SYSTEM_USERS is refused before anything is held. A real session
    // with room, so a request that got past the filter would hold slots; USER_ID has COURT_SCHEDULE
    // permissions but is not a system user, DENIED_USER_ID is in no group.
    @Test
    void aCallerOutsideSystemUsersIsRefused_andNothingIsHeld() throws SQLException {
        final CourtSchedule session = slotSession(10, false);
        for (final UUID caller : List.of(USER_ID, DENIED_USER_ID)) {
            final String requestId = newRequestId();
            try (Response refused = postCommand(BULK_PATH, BULK_MT, caller, bulkBody(requestId, session, 3))) {
                assertThat(caller + " must be refused", refused.getStatus(), is(FORBIDDEN.getStatusCode()));
            }
            assertThat("a refused caller leaves no idempotency record", count(REQUEST_ROWS, requestId), is(0));
        }
        assertThat(slotsLeft(session), is(10));
        assertThat(rowsOn(session), is(0));
    }

    // I12: a fault after the holds and the log are written rolls everything back, and a replay succeeds
    @Test
    void aFailedGrantRollsBackEverything_andAReplaySucceeds() throws SQLException {
        final CourtSchedule session = slotSession(10, false);
        final String requestId = newRequestId();
        final String suffix = UUID.randomUUID().toString().replace("-", "");
        final String function = "lpt2770_skip_grant_" + suffix;
        final String trigger = "lpt2770_skip_grant_trg_" + suffix;
        execute("CREATE FUNCTION " + function + "() RETURNS trigger AS $$ BEGIN "
                + "IF NEW.request_id = '" + requestId + "' THEN RETURN NULL; END IF; RETURN NEW; END; $$ LANGUAGE plpgsql");
        try {
            execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON bulk_reservation_request "
                    + "FOR EACH ROW EXECUTE FUNCTION " + function + "()");

            try (Response failed = bulk(requestId, session, 3)) {
                assertThat(failed.getStatus(), is(INTERNAL_SERVER_ERROR.getStatusCode()));
                assertThat(new JSONObject(failed.readEntity(String.class)).getString(ERROR), is("Internal Server Error"));
            }
            assertThat(rowsOn(session), is(0));
            assertThat(count("SELECT count(*) FROM booking_log WHERE court_schedule_id = ?", session.getCourtScheduleId()), is(0));
            assertThat(count(REQUEST_ROWS, requestId), is(0));
        } finally {
            execute("DROP TRIGGER IF EXISTS " + trigger + " ON bulk_reservation_request");
            execute("DROP FUNCTION IF EXISTS " + function + "()");
        }

        assertThat(granted(bulk(requestId, session, 3)), hasSize(3));
        assertThat(slotsLeft(session), is(7));
    }

    // I13 (CRA-468): the daily purge forgets bulk request ids past their 30-day retention, keeps
    // newer ones, and leaves the holds they granted alone
    @Test
    void thePurgeForgetsBulkRequestsOlderThanTheRetentionOnly() throws SQLException {
        final CourtSchedule session = slotSession(10, false);
        final String old = newRequestId();
        final String recent = newRequestId();
        assertThat(granted(bulk(old, session, 1)), hasSize(1));
        assertThat(granted(bulk(recent, session, 1)), hasSize(1));
        execute("UPDATE bulk_reservation_request SET created_at = now() - interval '31 days' WHERE request_id = '"
                + old + "'");

        purge();

        assertThat(count(REQUEST_ROWS, old), is(0));
        assertThat(count(REQUEST_ROWS, recent), is(1));
        assertThat("the holds themselves are not the purge's to forget", slotsLeft(session), is(8));
    }

    // ------------------------------------------------------------------ helpers

    /** CRA-468: the response body as JSON. */
    private static JSONObject jsonOf(final Response response) {
        return new JSONObject(response.readEntity(String.class));
    }

    /** Starts both calls together behind a latch and returns the granted ids of each. */
    private static List<List<String>> race(final ExecutorService threads, final java.util.function.Supplier<Response> first,
                                           final java.util.function.Supplier<Response> second) throws Exception {
        final CountDownLatch start = new CountDownLatch(1);
        final Future<Response> a = threads.submit(() -> {
            start.await();
            return first.get();
        });
        final Future<Response> b = threads.submit(() -> {
            start.await();
            return second.get();
        });
        start.countDown();
        final List<List<String>> both = new ArrayList<>();
        both.add(granted(a.get(30, SECONDS)));
        both.add(granted(b.get(30, SECONDS)));
        return both;
    }

    private Response bulk(final String requestId, final CourtSchedule session, final int numberOfSlots) {
        return postCommand(BULK_PATH, BULK_MT, SYSTEM_USER_ID, bulkBody(requestId, session, numberOfSlots));
    }

    /** One {@code POST /unconfirmedBooking} hold on the session, under a fresh booking id. */
    private Response single(final CourtSchedule session) {
        final JSONObject slot = new JSONObject()
                .put("courtScheduleId", session.getCourtScheduleId())
                .put("hearingStartTime", session.getSessionDate() + "T10:00:00.000Z");
        return postCommand("/unconfirmedBooking", "application/vnd.courtscheduler.create.unconfirmed.booking+json",
                SYSTEM_USER_ID, new JSONObject().put("provisionalSlots", new JSONArray().put(slot)).toString());
    }

    private static String bulkBody(final String requestId, final CourtSchedule session, final int numberOfSlots) {
        return body(requestId, session.getCourtScheduleId(), session.getSessionDate() + START_10AM, null, numberOfSlots);
    }

    private static String body(final String requestId, final String courtScheduleId, final String start,
                               final Integer duration, final int numberOfSlots) {
        final JSONObject json = new JSONObject()
                .put("requestId", requestId)
                .put("courtScheduleId", courtScheduleId)
                .put("hearingStartTime", start)
                .put("numberOfSlots", numberOfSlots);
        if (duration != null) {
            json.put("duration", duration);
        }
        return json.toString();
    }

    private Response send(final String body, final String accept) {
        return accept == null
                ? postCommandWithoutAccept(BULK_PATH, BULK_MT, SYSTEM_USER_ID, body)
                : postCommandWithAccept(BULK_PATH, BULK_MT, accept, SYSTEM_USER_ID, body);
    }

    private static List<String> granted(final Response response) {
        final String body = response.readEntity(String.class);
        assertThat("the bulk request must be granted: " + body, response.getStatus(), is(OK.getStatusCode()));
        return idsOf(new JSONObject(body));
    }

    private static List<String> idsOf(final JSONObject body) {
        final JSONArray array = body.getJSONArray(BOOKING_IDS);
        final List<String> ids = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            ids.add(array.getString(i));
        }
        return ids;
    }

    private static void assertRefused(final Response response, final String code) {
        final String body = response.readEntity(String.class);
        assertThat(body, response.getStatus(), is(UNPROCESSABLE));
        assertThat(new JSONObject(body).similar(new JSONObject().put(ERROR, code)), is(true));
    }

    private JSONArray bookingStatuses(final List<String> bookingIds) {
        try (Response response = postCommand(STATUS_PATH, STATUS_MT, SYSTEM_USER_ID,
                new JSONObject().put(BOOKING_IDS, bookingIds).toString())) {
            final String body = response.readEntity(String.class);
            assertThat("booking-status query must succeed: " + body, response.getStatus(), is(OK.getStatusCode()));
            return new JSONObject(body).getJSONArray(BOOKINGS);
        }
    }

    /** {@code POST /unconfirmedBooking/status} as the share check sends it: with {@code reserveIfExpired}. */
    private JSONObject bookingStatusReservingIfExpired(final String bookingId) {
        try (Response response = postCommand(STATUS_PATH, STATUS_MT, SYSTEM_USER_ID,
                new JSONObject().put(BOOKING_IDS, List.of(bookingId)).put("reserveIfExpired", true).toString())) {
            final String body = response.readEntity(String.class);
            assertThat("booking-status query must succeed: " + body, response.getStatus(), is(OK.getStatusCode()));
            return new JSONObject(body).getJSONArray(BOOKINGS).getJSONObject(0);
        }
    }

    private Response release(final List<String> bookingIds) {
        return postCommand(RELEASE_PATH, RELEASE_MT, SYSTEM_USER_ID, new JSONObject().put(BOOKING_IDS, bookingIds).toString());
    }

    /** Ages the booking's hold past its expiry and runs the nightly purge, which logs it EXPIRED. */
    private void expireAndPurge(final String bookingId) throws SQLException {
        final List<AllocatedListing> held = holdsOf(bookingId);
        assertThat(held, hasSize(1));
        databaseSeeder.updateAllocatedListingExpiresAt(held.get(0).getId(), LocalDate.now().minusDays(1));
        purge();
        assertThat("the purge must remove the hold", holdsOf(bookingId), hasSize(0));
    }

    /** Runs the daily purge ({@code POST /sessions}). */
    private void purge() {
        try (Response purged = postCommand("/sessions",
                "application/vnd.courtscheduler.purge-expired-reserved-sessions+json", SYSTEM_USER_ID, "{}")) {
            assertThat(purged.getStatus(), is(ACCEPTED.getStatusCode()));
        }
    }

    /** The UNCONFIRMED rows held under a booking id. */
    private List<AllocatedListing> holdsOf(final String bookingId) {
        return databaseReader.allocatedListings().stream()
                .filter(row -> bookingId.equals(row.getBookingId()))
                .filter(row -> row.getExpiresAt() != null)
                .toList();
    }

    private int slotsLeft(final CourtSchedule session) {
        return databaseReader.slotsLeft(session.getCourtScheduleId());
    }

    private int rowsOn(final CourtSchedule session) throws SQLException {
        return count("SELECT count(*) FROM allocated_listings WHERE court_schedule_id = ?", session.getCourtScheduleId());
    }

    private int count(final String sql, final String parameter) throws SQLException {
        try (Connection connection = databaseSeeder.getNewConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, parameter);
            try (ResultSet resultSet = statement.executeQuery()) {
                // CRA-468: the row check sits in an if (PMD CheckResultSet)
                if (resultSet.next()) {
                    return resultSet.getInt(1);
                }
                return fail("no row for " + sql);
            }
        }
    }

    private void execute(final String sql) throws SQLException {
        try (Connection connection = databaseSeeder.getNewConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private void deactivate(final CourtSchedule session) throws SQLException {
        try (Connection connection = databaseSeeder.getNewConnection();
             PreparedStatement statement = connection.prepareStatement("UPDATE court_schedule SET active = false WHERE id = ?")) {
            statement.setString(1, session.getCourtScheduleId());
            statement.executeUpdate();
        }
    }

    /** The real listing share payload ({@code courtscheduler.list.hearings-in-sessions}), as ProvisionalBookingIT sends it. */
    private static String listHearingsPayload(final String hearingId, final String bookingId, final CourtSchedule session) {
        return String.format(
                "{\"hearingSlots\":[{\"hearingId\":\"%s\",\"bookingId\":\"%s\",\"courtScheduleIds\":"
                        + "[{\"courtScheduleId\":\"%s\",\"hearingStartTime\":\"%sT10:00:00.000Z\"}]}]}",
                hearingId, bookingId, session.getCourtScheduleId(), session.getSessionDate());
    }

    private static String newRequestId() {
        return UUID.randomUUID().toString();
    }

    /** A slot-based session a week ahead, with the fields the reservation path depends on pinned. */
    private CourtSchedule slotSession(final int maxSlots, final boolean overbookable) throws SQLException {
        final CourtSchedule session = baseSession();
        session.setSlotBased(true);
        session.setMaxSlots(maxSlots);
        session.setAvailableSlots(maxSlots);
        session.setIsOverbookingAllowed(overbookable);
        databaseSeeder.insertCourtSchedule(session);
        return session;
    }

    /** A MAGISTRATES duration-based session of 360 minutes, with or without the AM/PM split. */
    private CourtSchedule durationSession(final boolean adSplit) throws SQLException {
        final CourtSchedule session = baseSession();
        session.setSlotBased(false);
        session.setSupportAdSplit(adSplit);
        session.setMaxDuration(360);
        session.setAvailableDuration(360);
        session.setIsOverbookingAllowed(false);
        session.setJurisdiction("MAGISTRATES");
        databaseSeeder.insertCourtSchedule(session);
        return session;
    }

    private static CourtSchedule baseSession() {
        final CourtSchedule session = RANDOM.nextObject(CourtSchedule.class);
        session.setCourtScheduleId(UUID.randomUUID().toString());
        session.setActive(true);
        session.setSessionDate(LocalDate.now().plusDays(7));
        session.setMaxSlots(5);
        session.setAvailableSlots(5);
        session.setMaxDuration(360);
        session.setAvailableDuration(360);
        return session;
    }
}
