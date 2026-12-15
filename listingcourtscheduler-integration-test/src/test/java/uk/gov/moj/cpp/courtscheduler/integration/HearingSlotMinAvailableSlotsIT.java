package uk.gov.moj.cpp.courtscheduler.integration;

import static java.util.UUID.randomUUID;
import static jakarta.ws.rs.core.Response.Status.BAD_REQUEST;
import static jakarta.ws.rs.core.Response.Status.OK;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static uk.gov.moj.cpp.platform.test.data.utils.FileUtil.getPayload;

import uk.gov.moj.cpp.courtscheduler.persist.entity.AllocatedListing;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonValue;
import jakarta.ws.rs.core.Response;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;

/**
 * LPT-2770: GET /hearingslots with the optional minAvailableSlots capacity filter, over HTTP
 * against the dockerised app. Mirrors the repository scenarios R1 to R6, plus real holds made
 * through POST /unconfirmedBooking and the defaults for the other parameters.
 */
class HearingSlotMinAvailableSlotsIT extends AbstractIT {

    private static final String HEARING_SLOTS_URL = "/hearingslots";
    private static final String GET_HEARING_SLOTS_ACCEPT = "application/vnd.courtscheduler.get.hearing.slots+json";
    private static final String GET_HEARING_IDS_ACCEPT = "application/vnd.courtscheduler.get.hearing.ids+json";
    private static final String CREATE_UNCONFIRMED_BOOKING = "application/vnd.courtscheduler.create.unconfirmed.booking+json";
    private static final String UNCONFIRMED_BOOKING_URL = "/unconfirmedBooking";
    private static final String UNCONFIRMED_BOOKING_FIXTURE = "courtscheduler.create.unconfirmed.booking.json";
    private static final String COURTSCHEDULER_ID_PLACEHOLDER = "COURTSCHEDULER_ID";
    private static final String MIN_AVAILABLE_SLOTS = "minAvailableSlots";
    private static final String IS_SLOT_BASED = "isSlotBased";
    private static final String PAGE_SIZE = "pageSize";
    private static final String PAGE_NUMBER = "pageNumber";
    private static final String RESULTS = "results";
    private static final String PAGE_COUNT = "pageCount";
    private static final String HEARING_SLOTS = "hearingSlots";
    private static final String COURT_SCHEDULE_ID = "courtScheduleId";
    private static final String AVAILABLE_SLOTS = "availableSlots";
    private static final String ERROR = "error";
    private static final String MAGISTRATES = "MAGISTRATES";
    private static final String OU_CODE = "B01LY00";
    private static final String BUSINESS_TYPE = "APPLS";
    private static final String PANEL = "ADULT";
    private static final String TWENTY_FIVE = "25";
    private static final int MAX_SLOTS = 30;
    private static final LocalDate SESSION_DATE = LocalDate.now(ZoneOffset.UTC).plusDays(14);

    private int nextCourtRoom = 1;

    @Test
    void shouldReturnOnlySlotBasedSessionsWithEnoughFreeSlots() throws SQLException { // I1
        final List<String> passing = seedR1();
        final Map<String, Object> params = params(TWENTY_FIVE);
        params.remove(IS_SLOT_BASED);

        final JsonObject body = search(params);

        assertThat(body.getInt(RESULTS), is(2));
        assertThat(body.getInt(PAGE_COUNT), is(1));
        assertThat(idsOf(body), containsInAnyOrder(passing.toArray()));
        assertThat(availableSlotsOf(body, passing.get(0)), is(30));
        assertThat(availableSlotsOf(body, passing.get(1)), is(25));
    }

    @Test
    void shouldCountUnconfirmedHoldsMadeThroughTheApiAsTaken() throws SQLException { // I2
        final String sessionE = insertSession(MAX_SLOTS, true, false);
        bookConfirmed(sessionE, 5);
        for (int i = 0; i < 3; i++) {
            reserveOneSession(sessionE);
        }

        final JsonObject atTwentyThree = search(params("23"));
        assertThat(atTwentyThree.getInt(RESULTS), is(0));

        final JsonObject atTwentyTwo = search(params("22"));
        assertThat(atTwentyTwo.getInt(RESULTS), is(1));
        assertThat(availableSlotsOf(atTwentyTwo, sessionE), is(22));
    }

    @Test
    void shouldKeepCountingAnExpiredHoldUntilItIsPurged() throws SQLException { // I2, expired hold
        final String sessionE = insertSession(MAX_SLOTS, true, false);
        bookConfirmed(sessionE, 5);
        final String bookingId = reserveOneSession(sessionE);
        final AllocatedListing hold = databaseReader.allocatedListings().stream()
                .filter(row -> bookingId.equals(row.getBookingId()))
                .findFirst()
                .orElseThrow();
        databaseSeeder.updateAllocatedListingExpiresAt(hold.getId(), LocalDate.now(ZoneOffset.UTC).minusDays(1));

        // 25 free without the hold, 24 with it: the expired, unpurged hold still counts.
        assertThat(search(params(TWENTY_FIVE)).getInt(RESULTS), is(0));
        assertThat(search(params("24")).getInt(RESULTS), is(1));
    }

    @Test
    void shouldReturnOverbookableSlotSessionRegardlessOfFreeSlots() throws SQLException { // I3
        final String sessionF = insertSession(10, true, true);
        bookConfirmed(sessionF, 12);
        insertSession(MAX_SLOTS, false, true); // duration-based and overbookable: excluded
        final Map<String, Object> params = params(TWENTY_FIVE);
        params.remove(IS_SLOT_BASED);

        final JsonObject body = search(params);

        assertThat(body.getInt(RESULTS), is(1));
        assertThat(idsOf(body), containsInAnyOrder(sessionF));
        assertThat(availableSlotsOf(body, sessionF), is(-2));
    }

    @Test
    void shouldCountAndPageTheFilteredSet() throws SQLException { // I4
        final List<String> qualifying = seedR4();
        final Map<String, Object> params = params(TWENTY_FIVE);
        params.put(PAGE_SIZE, "2");

        final JsonObject pageOne = search(params);
        params.put(PAGE_NUMBER, "2");
        final JsonObject pageTwo = search(params);
        params.put(PAGE_NUMBER, "3");
        final JsonObject pageThree = search(params);

        // LPT-2770: failing sessions sort first and between the qualifying ones, so paging the
        // unfiltered rows and dropping failures afterwards would give different pages
        assertThat(pageOne.getInt(RESULTS), is(3));
        assertThat(pageOne.getInt(PAGE_COUNT), is(2));
        assertThat(idsOf(pageOne), is(qualifying.subList(0, 2)));
        assertThat(pageTwo.getInt(RESULTS), is(3));
        assertThat(pageTwo.getInt(PAGE_COUNT), is(2));
        assertThat(idsOf(pageTwo), is(qualifying.subList(2, 3)));
        // A page past the end is empty but keeps the filtered totals.
        assertThat(pageThree.getInt(RESULTS), is(3));
        assertThat(pageThree.getInt(PAGE_COUNT), is(2));
        assertThat(pageThree.getJsonArray(HEARING_SLOTS), is(empty()));
    }

    @Test
    void shouldLeaveTheResponseUnchangedWithoutTheParameter() throws SQLException { // I5
        // Inserted first, so it sorts first by court room name and lands on page 1.
        final String fullSession = insertSession(MAX_SLOTS, true, false);
        bookConfirmed(fullSession, MAX_SLOTS);
        seedR4();
        final Map<String, Object> params = params(null);
        params.put(PAGE_SIZE, "4");

        final JsonObject body = search(params);

        // As today: the full session is counted in SQL but dropped from the page in memory.
        assertThat(body.getInt(RESULTS), is(6));
        assertThat(body.getInt(PAGE_COUNT), is(2));
        assertThat(body.getJsonArray(HEARING_SLOTS), hasSize(3));
        assertThat(idsOf(body), not(hasItem(fullSession)));
    }

    @Test
    void shouldReturnEmptyListWithZeroTotalsWhenNothingMatches() throws SQLException { // I6
        bookConfirmed(insertSession(MAX_SLOTS, true, false), 10);

        final JsonObject body = search(params(TWENTY_FIVE));

        assertThat(body.getInt(RESULTS), is(0));
        assertThat(body.getInt(PAGE_COUNT), is(0));
        assertThat(body.getJsonArray(HEARING_SLOTS), is(empty()));
    }

    @Test
    void shouldValidateThenIgnoreTheParameterForHearingIds() throws SQLException { // I8
        bookConfirmed(insertSession(MAX_SLOTS, true, false), 1);

        final Reply without = get(GET_HEARING_IDS_ACCEPT, params(null));
        // LPT-2770: 30 is more than the session's 29 free slots, so a capacity filter would drop it
        final Reply with = get(GET_HEARING_IDS_ACCEPT, params("30"));

        assertThat(without.status(), is(OK.getStatusCode()));
        assertThat(with.status(), is(OK.getStatusCode()));
        final JsonObject withoutBody = withoutMetadata(without.body());
        assertThat(withoutBody.getInt(RESULTS), is(1));
        assertThat(withoutMetadata(with.body()), is(withoutBody));
    }

    @Test
    void shouldReturnEmptyForIsSlotBasedFalseEvenWithBusinessType() throws SQLException { // I8
        insertSession(MAX_SLOTS, true, false);
        final Map<String, Object> params = params("5");
        params.put(IS_SLOT_BASED, "false");
        params.put("businessType", BUSINESS_TYPE);

        final JsonObject body = search(params);

        assertThat(body.getInt(RESULTS), is(0));
        assertThat(body.getInt(PAGE_COUNT), is(0));
        assertThat(body.getJsonArray(HEARING_SLOTS), is(empty()));
    }

    @Test
    void shouldStillApplyTheFilterWhenShowOverbookedSlotsIsSent() throws SQLException { // I8
        final List<String> passing = seedR1();
        final Map<String, Object> params = params(TWENTY_FIVE);
        params.put("showOverbookedSlots", "true");

        final JsonObject body = search(params);

        assertThat(body.getInt(RESULTS), is(2));
        assertThat(idsOf(body), containsInAnyOrder(passing.toArray()));
    }

    @Test
    void shouldTreatABlankValueAsNotSent() throws SQLException { // I9
        seedR1();

        final JsonObject without = search(params(null));
        final JsonObject blank = search(params(""));

        assertThat(blank.getInt(RESULTS), is(without.getInt(RESULTS)));
        assertThat(blank.getInt(PAGE_COUNT), is(without.getInt(PAGE_COUNT)));
        assertThat(idsOf(blank), is(idsOf(without)));
        assertThat(blank.getInt(RESULTS), is(3)); // the three slot-based R1 sessions, unfiltered
    }

    @Test
    void shouldRejectZeroForHearingIdsToo() { // I9
        final Reply reply = get(GET_HEARING_IDS_ACCEPT, params("0"));

        assertThat(reply.status(), is(BAD_REQUEST.getStatusCode()));
        assertThat(new JSONObject(reply.body()).getString(ERROR), is("minAvailableSlots must be 1 or more"));
    }

    // ---- helpers ----

    /** R1: 30 free, 20 free, 25 free (boundary), and a duration-based session; returns the two that pass at 25. */
    private List<String> seedR1() throws SQLException {
        final String free30 = insertSession(MAX_SLOTS, true, false);
        bookConfirmed(insertSession(MAX_SLOTS, true, false), 10);
        final String free25 = insertSession(MAX_SLOTS, true, false);
        bookConfirmed(free25, 5);
        insertSession(MAX_SLOTS, false, false);
        return List.of(free30, free25);
    }

    /**
     * R4: three sessions that qualify at 25 and two that do not, inserted (so sorted) as fail,
     * qualify, fail, qualify, qualify; returns the three qualifying ones in sort order.
     */
    private List<String> seedR4() throws SQLException {
        bookConfirmed(insertSession(MAX_SLOTS, true, false), 10);
        final String free30A = insertSession(MAX_SLOTS, true, false);
        bookConfirmed(insertSession(MAX_SLOTS, true, false), 6);
        final String free30B = insertSession(MAX_SLOTS, true, false);
        final String free25 = insertSession(MAX_SLOTS, true, false);
        bookConfirmed(free25, 5);
        return List.of(free30A, free30B, free25);
    }

    /** The consumer's request shape; a null value leaves minAvailableSlots out. */
    private static Map<String, Object> params(final String minAvailableSlots) {
        final Map<String, Object> params = new HashMap<>();
        params.put("panel", PANEL);
        params.put("sessionStartDate", SESSION_DATE.toString());
        params.put("sessionEndDate", SESSION_DATE.toString());
        params.put("ouCode", OU_CODE);
        params.put(PAGE_SIZE, "10");
        params.put(PAGE_NUMBER, "1");
        params.put("jurisdiction", MAGISTRATES);
        params.put(IS_SLOT_BASED, "true");
        params.put("status", "FINAL");
        if (minAvailableSlots != null) {
            params.put(MIN_AVAILABLE_SLOTS, minAvailableSlots);
        }
        return params;
    }

    /** Status and body of one GET /hearingslots call. */
    private record Reply(int status, String body) {
    }

    private Reply get(final String accept, final Map<String, Object> params) {
        try (Response response = getCommand(getRequestParams(HEARING_SLOTS_URL, accept, SYSTEM_USER_ID, params))) {
            return new Reply(response.getStatus(), response.readEntity(String.class));
        }
    }

    /** The hearing-slots search, asserted 200. */
    private JsonObject search(final Map<String, Object> params) {
        final Reply reply = get(GET_HEARING_SLOTS_ACCEPT, params);
        assertThat("expected 200: " + reply.body(), reply.status(), is(OK.getStatusCode()));
        return stringToJsonObjectConverter.convert(reply.body());
    }

    private JsonObject withoutMetadata(final String body) {
        final JsonObjectBuilder builder = Json.createObjectBuilder(stringToJsonObjectConverter.convert(body));
        builder.remove("_metadata");
        return builder.build();
    }

    private static List<String> idsOf(final JsonObject body) {
        final JsonArray slots = body.getJsonArray(HEARING_SLOTS);
        return slots.stream()
                .map(JsonValue::asJsonObject)
                .map(slot -> slot.getString(COURT_SCHEDULE_ID))
                .toList();
    }

    private static int availableSlotsOf(final JsonObject body, final String courtScheduleId) {
        return body.getJsonArray(HEARING_SLOTS).stream()
                .map(JsonValue::asJsonObject)
                .filter(slot -> courtScheduleId.equals(slot.getString(COURT_SCHEDULE_ID)))
                .findFirst()
                .orElseThrow()
                .getInt(AVAILABLE_SLOTS);
    }

    /** A real hold through POST /unconfirmedBooking, as ProvisionalBookingIT makes them; returns the booking id. */
    private String reserveOneSession(final String courtScheduleId) {
        final String payload = getPayload(UNCONFIRMED_BOOKING_FIXTURE)
                .replace(COURTSCHEDULER_ID_PLACEHOLDER, courtScheduleId);
        try (Response response = postCommand(UNCONFIRMED_BOOKING_URL, CREATE_UNCONFIRMED_BOOKING, SYSTEM_USER_ID, payload)) {
            final String body = response.readEntity(String.class);
            assertThat("the pick must succeed: " + body, response.getStatus(), is(OK.getStatusCode()));
            return new JSONObject(body).getString("bookingId");
        }
    }

    /** A FINAL MAGISTRATES session on SESSION_DATE in its own court room; room names sort in insert order. */
    private String insertSession(final int maxSlots, final boolean slotBased, final boolean overbookingAllowed)
            throws SQLException {
        final String courtRoomId = String.valueOf(nextCourtRoom);
        nextCourtRoom++;
        final CourtSchedule schedule = RANDOM.nextObject(CourtSchedule.class);
        schedule.setCourtScheduleId(randomUUID().toString());
        schedule.setSlotBased(slotBased);
        schedule.setIsDraft(false);
        schedule.setOuCode(OU_CODE);
        schedule.setCourtRoomId(courtRoomId);
        schedule.setBusinessType(BUSINESS_TYPE);
        schedule.setSessionDate(SESSION_DATE);
        schedule.setCourtSession("AM");
        schedule.setActive(true);
        schedule.setCourtRoomNumber(1);
        schedule.setCourtHouseName("LPT2770 Court House");
        schedule.setCourtRoomName(String.format("Court Room %03d", Integer.parseInt(courtRoomId)));
        schedule.setOperationalUnit(OU_CODE);
        schedule.setPanel(PANEL);
        schedule.setMaxSlots(maxSlots);
        schedule.setMaxDuration(240);
        schedule.setAvailableSlots(maxSlots);
        schedule.setAvailableDuration(240);
        schedule.setCourtHouseId("CH" + OU_CODE);
        schedule.setSupportAdSplit(false);
        schedule.setIsOverbookingAllowed(overbookingAllowed);
        schedule.setMaxAdMorningDuration(0);
        schedule.setMaxAdAfternoonDuration(0);
        schedule.setJurisdiction(MAGISTRATES);
        databaseSeeder.insertCourtSchedule(schedule);
        return schedule.getCourtScheduleId();
    }

    /** Confirmed rows on a slot-based session: duration 1 each, distinct hearing ids. */
    private void bookConfirmed(final String courtScheduleId, final int count) throws SQLException {
        for (int i = 0; i < count; i++) {
            databaseSeeder.insertAllocatedListing(confirmedListing(courtScheduleId));
        }
    }

    private static AllocatedListing confirmedListing(final String courtScheduleId) {
        final AllocatedListing listing = new AllocatedListing();
        listing.setId(randomUUID().toString());
        listing.setCourtScheduleId(courtScheduleId);
        listing.setHearingId(randomUUID().toString());
        listing.setBookingId(randomUUID().toString());
        listing.setOucode(OU_CODE);
        listing.setCourtRoomId(1);
        listing.setRotaBusinessType(BUSINESS_TYPE);
        listing.setDuration(1);
        listing.setHearingStartTime(SESSION_DATE.atTime(10, 0).toInstant(ZoneOffset.UTC));
        return listing;
    }
}
