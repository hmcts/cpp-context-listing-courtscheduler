package uk.gov.moj.cpp.courtscheduler.integration;

import static jakarta.json.Json.createReader;
import static jakarta.ws.rs.core.Response.Status.BAD_REQUEST;
import static jakarta.ws.rs.core.Response.Status.OK;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

import uk.gov.moj.cpp.courtscheduler.persist.entity.AllocatedListing;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule;

import java.io.StringReader;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.core.Response;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Integration tests for the CROWN multi-day search-and-book path, now served by
 * {@code POST /hearings/{hearingId}} with media type
 * {@code application/vnd.courtscheduler.crown.search.and.book+json} (was the retired
 * {@code GET /multidaysearchandbook/hearingslots}).
 *
 * <p>The request carries an anchor {@code courtScheduleId}, a total {@code durationInMinutes}
 * (&gt;360 selects the multi-day path), {@code courtCentreId}, {@code hearingDate} and the
 * {@code hearingId}. The engine discovers consecutive weekday sessions in the same court room +
 * business type starting from the anchor's date and BOOKS them (allocated_listings rows). The
 * response returns the booked {@code sessions} (empty when no qualifying consecutive run exists —
 * the multi-day path returns 200 with an empty list, it does not 404).
 *
 * <p>Sister unit tests live in {@code SlotsUpdateServiceTest} / {@code CourtSchedulerApiTest};
 * these ITs cover concerns that need a real database — same-room/centre/businessType constraints,
 * the effect of pre-existing allocations on per-day availability, idempotency, and historic dates.
 */
class MultiDaySearchAndBookIT extends AbstractIT {
    private static final String BTX_2 = "BTX";
    private static final String BTY = "BTY";
    private static final String MOVE_2 = "MOVE";
    private static final String OU_A = "OU-A";


    private static final String ACCEPT = "application/vnd.courtscheduler.crown.search.and.book+json";

    /** Default SQL anchor date — a Monday well into the future to avoid past-date filtering. */
    private static final LocalDate ANCHOR_MONDAY = LocalDate.now().plusDays(daysUntilNextMonday()).plusDays(7);

    private static final String CENTRE_A = "centre-A";
    private static final String COURT_SCHEDULE_ID = "courtScheduleId";

    // --- Gap #1 + #14: end-to-end happy path returns N courtScheduleIds INCLUDING the anchor ---

    @Test
    void shouldReturnAndBookConsecutiveWeekdaySessionsIncludingAnchor() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();

        // Three consecutive weekday sessions in the same room + businessType.
        final String day1Id = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day3Id = seedSession(ANCHOR_MONDAY.plusDays(2), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        final Response response = callCrown(day1Id, CENTRE_A, ANCHOR_MONDAY, 1080, hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        final List<String> returnedIds = extractCourtScheduleIds(body(response));
        assertThat("response includes the anchor courtScheduleId and the two subsequent days, in order",
                returnedIds, contains(day1Id, day2Id, day3Id));

        // Verify that allocated_listings rows were created for all three sessions for this hearing.
        final List<AllocatedListing> bookedRows = databaseReader.allocatedListings().stream()
                .filter(al -> hearingId.equals(al.getHearingId()))
                .collect(Collectors.toList());
        final List<String> bookedIds = bookedRows.stream()
                .map(AllocatedListing::getCourtScheduleId)
                .collect(Collectors.toList());
        assertThat("all three days are booked in allocated_listings", bookedIds,
                containsInAnyOrder(day1Id, day2Id, day3Id));
        final List<String> bookedBusinessTypes = bookedRows.stream()
                .map(AllocatedListing::getRotaBusinessType)
                .collect(Collectors.toList());
        assertThat("rotaBusinessType is persisted on each allocated_listings row",
                bookedBusinessTypes, containsInAnyOrder(BTX_2, BTX_2, BTX_2));
    }

    // --- Gap #2: same-room constraint ---

    @Test
    void shouldReturnEmptyWhenSubsequentSessionsAreInDifferentCourtRoom() throws Exception {
        final String roomA = UUID.randomUUID().toString();
        final String roomB = UUID.randomUUID().toString();

        final String day1Anchor = seedSession(ANCHOR_MONDAY, roomA, BTX_2, CENTRE_A, OU_A, false, false, 360);
        // Day 2 + 3 exist on the right dates but in a DIFFERENT room — must be excluded.
        seedSession(ANCHOR_MONDAY.plusDays(1), roomB, BTX_2, CENTRE_A, OU_A, false, false, 360);
        seedSession(ANCHOR_MONDAY.plusDays(2), roomB, BTX_2, CENTRE_A, OU_A, false, false, 360);

        final Response response = callCrown(day1Anchor, CENTRE_A, ANCHOR_MONDAY, 1080, UUID.randomUUID().toString());

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat("multiday must not cross court-room boundaries",
                extractCourtScheduleIds(body(response)), is(empty()));
    }

    // --- Gap #3: same-centre (ouCode) constraint ---

    @Test
    void shouldReturnEmptyWhenSubsequentSessionsAreInDifferentOuCode() throws Exception {
        final String roomId = UUID.randomUUID().toString();

        final String day1Anchor = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        // Same room id but different ouCode (i.e. different operational unit) → excluded by SQL filter.
        seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, "centre-B", "OU-B", false, false, 360);
        seedSession(ANCHOR_MONDAY.plusDays(2), roomId, BTX_2, "centre-B", "OU-B", false, false, 360);

        final Response response = callCrown(day1Anchor, CENTRE_A, ANCHOR_MONDAY, 1080, UUID.randomUUID().toString());

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat("multiday must not cross ouCode boundaries",
                extractCourtScheduleIds(body(response)), is(empty()));
    }

    // --- Gap #11: businessType consistency ---

    @Test
    void shouldReturnEmptyWhenSubsequentSessionsHaveDifferentBusinessType() throws Exception {
        final String roomId = UUID.randomUUID().toString();

        final String day1Anchor = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        // Different businessType → excluded by SQL filter even though room + centre match.
        seedSession(ANCHOR_MONDAY.plusDays(1), roomId, "BTY", CENTRE_A, OU_A, false, false, 360);
        seedSession(ANCHOR_MONDAY.plusDays(2), roomId, "BTY", CENTRE_A, OU_A, false, false, 360);

        final Response response = callCrown(day1Anchor, CENTRE_A, ANCHOR_MONDAY, 1080, UUID.randomUUID().toString());

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat("multiday must not cross businessType boundaries",
                extractCourtScheduleIds(body(response)), is(empty()));
    }

    // --- Gap #4 (rewritten for F1, court-calendar always-assign rule): pre-existing
    // allocated_listings on a later day no longer block — the short day is overbooked. ---

    @Test
    void shouldBookAllDaysWhenLaterDayHasPreExistingAllocationsThatReduceAvailability() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();

        final String day1Anchor = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day3Id = seedSession(ANCHOR_MONDAY.plusDays(2), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        // Pre-existing allocation from another hearing on day 2 consumes 200 of 360 minutes.
        // F1: the shortfall is advisory — the booking must proceed and overbook day 2.
        databaseSeeder.insertAllocatedListing(allocatedListing(day2Id, UUID.randomUUID().toString(), 200));

        final Response response = callCrown(day1Anchor, CENTRE_A, ANCHOR_MONDAY, 1080, hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat("books all three days despite day 2's reduced availability (always-assign rule)",
                extractCourtScheduleIds(body(response)), contains(day1Anchor, day2Id, day3Id));

        assertThat("three new allocated_listings written alongside the pre-existing one",
                databaseReader.allocatedListings().size(), is(4));
    }

    // --- F1 (court-calendar always-assign rule): the reported defect scenario — a day with NO
    // availability and is_overbooking_allowed=false must not block the multiday assignment. ---

    @Test
    void shouldBookAllDaysWhenADayIsFullyBookedAndOverbookingDisallowed() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();

        final String day1Anchor = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        // Day 2 is FULLY booked by another hearing and overbooking is NOT allowed — previously the
        // whole 2-day block was rejected and the hearing stayed unassigned (RC-1).
        databaseSeeder.insertAllocatedListing(allocatedListing(day2Id, UUID.randomUUID().toString(), 360));

        final Response response = callCrown(day1Anchor, CENTRE_A, ANCHOR_MONDAY, 720, hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat("the hearing is assigned to both days, overbooking the full day",
                extractCourtScheduleIds(body(response)), contains(day1Anchor, day2Id));

        final List<AllocatedListing> hearingRows = databaseReader.allocatedListings().stream()
                .filter(al -> hearingId.equals(al.getHearingId()))
                .collect(Collectors.toList());
        assertThat("both days booked for this hearing, 360 minutes each", hearingRows.size(), is(2));
        assertThat(hearingRows.stream().map(AllocatedListing::getDuration).collect(Collectors.toList()),
                containsInAnyOrder(360, 360));
    }

    // --- Gap #16: historic / past-date anchor ---

    @Test
    void shouldReturnEmptyWhenAnchorIsInThePast() throws Exception {
        final String roomId = UUID.randomUUID().toString();

        // Anchor in the past — even though the SQL doesn't explicitly exclude past dates,
        // the only "consecutive" sessions seeded here ARE in the past, so this is effectively
        // a smoke test that historic anchors don't blow up. If product later requires explicit
        // rejection of past anchors, this test will need to be tightened.
        final LocalDate pastMonday = LocalDate.now().minusDays(daysUntilNextMonday()).minusDays(28);
        final String day1Anchor = seedSession(pastMonday, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        final Response response = callCrown(day1Anchor, CENTRE_A, pastMonday, 1080, UUID.randomUUID().toString());

        // Only 1 candidate exists (the anchor) — service needs 3 → returns empty.
        // The endpoint must respond 200 with an empty array, not error.
        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat(extractCourtScheduleIds(body(response)), is(empty()));
    }

    // --- Gap #6: idempotency — repeated call must not double-book ---

    @Test
    void shouldNotDoubleBookWhenSameRequestRepeatedAndOverbookingDisallowed() throws Exception {
        // The first call books all three days. A repeat with the SAME hearingId AND the SAME anchor
        // is a genuine retry: the idempotency guard short-circuits (no re-search, no re-book) but
        // returns the EXISTING booked sessions (SPRDT-1089 STE ns-ste-ccm-34 fix) rather than an
        // empty list, so a caller's enrichment doesn't collapse on a harmless retry.
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();

        final String day1Anchor = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day3Id = seedSession(ANCHOR_MONDAY.plusDays(2), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        // First call books all three days.
        final Response first = callCrown(day1Anchor, CENTRE_A, ANCHOR_MONDAY, 1080, hearingId);
        assertThat(first.getStatus(), is(OK.getStatusCode()));
        assertThat(extractCourtScheduleIds(body(first)).size(), is(3));
        assertThat("first call writes 3 allocated_listings",
                databaseReader.allocatedListings().size(), is(3));

        // Second call with the same hearingId AND the same anchor: idempotency guard short-circuits
        // the search/book, but the EXISTING three sessions are returned (not emptyList).
        final Response second = callCrown(day1Anchor, CENTRE_A, ANCHOR_MONDAY, 1080, hearingId);
        assertThat(second.getStatus(), is(OK.getStatusCode()));
        assertThat("second call (same anchor) returns the existing booked sessions, not empty",
                extractCourtScheduleIds(body(second)), containsInAnyOrder(day1Anchor, day2Id, day3Id));
        assertThat("no additional allocated_listings written by retry",
                databaseReader.allocatedListings().size(), is(3));
    }

    // --- SPRDT-1089 STE ns-ste-ccm-34 fix: a multi-day MOVE when the hearing already has
    // allocated_listings rows but is re-searched with a DIFFERENT anchor (e.g. update-hearing-for-
    // listing picked a different FINAL session). Must release the old rows and book the new run,
    // tagging source=MOVE, instead of short-circuiting with an empty sessions list. ---

    @Test
    void shouldMoveHearingWhenReSearchedWithDifferentAnchorAfterExistingAllocation() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String newRoomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();

        // Original three-day allocation (as if booked unallocated, one row per day).
        final String oldDay1 = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String oldDay2 = seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String oldDay3 = seedSession(ANCHOR_MONDAY.plusDays(2), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final Response first = callCrown(oldDay1, CENTRE_A, ANCHOR_MONDAY, 1080, hearingId);
        assertThat(first.getStatus(), is(OK.getStatusCode()));
        assertThat("first call writes 3 allocated_listings", databaseReader.allocatedListings().size(), is(3));

        // A NEW consecutive run in a different room, one week later — mirrors update-hearing-for-listing
        // supplying a different FINAL session anchor.
        final LocalDate newMonday = ANCHOR_MONDAY.plusWeeks(1);
        final String newDay1 = seedSession(newMonday, newRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String newDay2 = seedSession(newMonday.plusDays(1), newRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String newDay3 = seedSession(newMonday.plusDays(2), newRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        final Response moveResponse = callCrown(newDay1, CENTRE_A, newMonday, 1080, hearingId);

        assertThat(moveResponse.getStatus(), is(OK.getStatusCode()));
        // Read the entity exactly once — a second readEntity on the same Response throws
        // RESTEASY003765 (Response is closed).
        final String moveBody = body(moveResponse);
        assertThat("move books the new consecutive run",
                extractCourtScheduleIds(moveBody), containsInAnyOrder(newDay1, newDay2, newDay3));
        assertThat(moveBody, containsString("\"source\":\"MOVE\""));

        // Old rows released, new rows booked — total stays at 3, all pointing at the new run.
        final List<AllocatedListing> rowsAfterMove = databaseReader.allocatedListings().stream()
                .filter(al -> hearingId.equals(al.getHearingId()))
                .collect(Collectors.toList());
        assertThat("old allocation released, new allocation booked — 3 rows total", rowsAfterMove.size(), is(3));
        final List<String> scheduleIdsAfterMove = rowsAfterMove.stream()
                .map(AllocatedListing::getCourtScheduleId)
                .collect(Collectors.toList());
        assertThat("rows now point at the NEW run, not the old one",
                scheduleIdsAfterMove, containsInAnyOrder(newDay1, newDay2, newDay3));
        assertThat("old sessions no longer carry this hearing's allocation",
                scheduleIdsAfterMove, not(containsInAnyOrder(oldDay1, oldDay2, oldDay3)));
        assertThat("moved rows are tagged source=MOVE",
                rowsAfterMove.stream().map(AllocatedListing::getSource).collect(Collectors.toList()),
                containsInAnyOrder(MOVE_2, MOVE_2, MOVE_2));
    }

    // --- SPRDT-1089: live STE bug (hearing 00b7b8bd/072b7512) — a MOVE re-anchored on a
    // CONTINUATION day of the hearing's OWN existing block (not the block's first/earliest day).
    // The retry-idempotency guard used to match on "anchor is ANY existing row", so this case was
    // wrongly treated as a replay and the old block was returned unchanged. Anchor-strict detection
    // (idempotent ONLY when the anchor equals the block's first session) must recognise this as a
    // genuine move: release the old block and book a fresh consecutive run starting at the anchor's
    // date, even though the new run overlaps two of the hearing's own currently-held days. ---

    @Test
    void shouldMoveHearingWhenReAnchoredAtLaterDayOfExistingBlock() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();

        // Four consecutive weekday sessions in the same room — enough for the original 3-day block
        // AND the new 3-day block that starts one day later (re-using day2/day3, adding day4).
        final String day1Id = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day3Id = seedSession(ANCHOR_MONDAY.plusDays(2), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day4Id = seedSession(ANCHOR_MONDAY.plusDays(3), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        // Book the original 3-day block: [day1, day2, day3].
        final Response first = callCrown(day1Id, CENTRE_A, ANCHOR_MONDAY, 1080, hearingId);
        assertThat(first.getStatus(), is(OK.getStatusCode()));
        assertThat("first call writes 3 allocated_listings", databaseReader.allocatedListings().size(), is(3));

        // Re-anchor the SAME hearing at day2 — a continuation day of its own existing block, not the
        // block's first day. This must be treated as a genuine MOVE to [day2, day3, day4], not an
        // idempotent replay of [day1, day2, day3].
        final Response moveResponse = callCrown(day2Id, CENTRE_A, ANCHOR_MONDAY.plusDays(1), 1080, hearingId);

        assertThat(moveResponse.getStatus(), is(OK.getStatusCode()));
        final String moveBody = body(moveResponse);
        assertThat("new block starts at day2 and runs 3 consecutive business days",
                extractCourtScheduleIds(moveBody), contains(day2Id, day3Id, day4Id));
        assertThat(moveBody, containsString("\"source\":\"MOVE\""));

        // Old day1 booking released, new block booked — total stays at 3 rows for this hearing.
        final List<AllocatedListing> rowsAfterMove = databaseReader.allocatedListings().stream()
                .filter(al -> hearingId.equals(al.getHearingId()))
                .collect(Collectors.toList());
        assertThat("old day1 released, new 3-day block booked — 3 rows total", rowsAfterMove.size(), is(3));
        final List<String> scheduleIdsAfterMove = rowsAfterMove.stream()
                .map(AllocatedListing::getCourtScheduleId)
                .collect(Collectors.toList());
        assertThat("rows now point at [day2, day3, day4]",
                scheduleIdsAfterMove, containsInAnyOrder(day2Id, day3Id, day4Id));
        assertThat("day1 no longer carries this hearing's allocation",
                scheduleIdsAfterMove, not(org.hamcrest.Matchers.hasItem(day1Id)));
        assertThat("moved rows are tagged source=MOVE",
                rowsAfterMove.stream().map(AllocatedListing::getSource).collect(Collectors.toList()),
                containsInAnyOrder(MOVE_2, MOVE_2, MOVE_2));

        // Counters restored on the released day1 — back to its full 360-minute capacity.
        final CourtSchedule day1AfterMove = databaseReader.courtScheduleById(day1Id);
        assertThat("day1's availableDuration is restored after release",
                day1AfterMove.getAvailableDuration(), is(360));
    }

    // --- Single→multi-day conversion (update-hearing-for-listing): a hearing already booked on
    // ONE day is extended to two days, anchored on its OWN booked session. Two traps must both be
    // avoided: (1) the idempotency guard must not misread the request as a replay of the existing
    // 1-day block — the anchor matches the block's first day but the day count differs, so it is a
    // RESIZE; and (2) the availability check must not count the hearing's own not-yet-released 360
    // minutes against the anchor day (reclaimHearingsOwnCapacity). Before the fix this returned the
    // existing single session untouched and day 2 was never booked. ---

    @Test
    void shouldExtendSingleDayHearingToMultiDayWhenAnchoredOnItsOwnBookedSession() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();

        final String day1Id = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        // The hearing's existing single-day booking fully consumes day 1's capacity.
        databaseSeeder.insertAllocatedListing(allocatedListing(day1Id, hearingId, 360));

        // Convert to 2 days (720 mins), anchored on the hearing's own day-1 session.
        final Response response = callCrown(day1Id, CENTRE_A, ANCHOR_MONDAY, 720, hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        final String responseBody = body(response);
        assertThat("conversion books BOTH days, not just the pre-existing one",
                extractCourtScheduleIds(responseBody), contains(day1Id, day2Id));

        // The old single-day row is replaced by the 2-day block — exactly 2 rows for this hearing,
        // no duplicate allocation left behind on day 1.
        final List<AllocatedListing> rowsAfterConversion = databaseReader.allocatedListings().stream()
                .filter(al -> hearingId.equals(al.getHearingId()))
                .collect(Collectors.toList());
        assertThat("single-day booking replaced by a 2-day block", rowsAfterConversion.size(), is(2));
        assertThat(rowsAfterConversion.stream()
                        .map(AllocatedListing::getCourtScheduleId)
                        .collect(Collectors.toList()),
                containsInAnyOrder(day1Id, day2Id));
        assertThat("the 720-minute total is split evenly across the two booked days",
                rowsAfterConversion.stream().map(AllocatedListing::getDuration).collect(Collectors.toList()),
                containsInAnyOrder(360, 360));
    }

    /**
     * Idempotency holds even when sessions allow overbooking: the (court_schedule_id, hearing_id)
     * guard means repeating the same call with the same hearingId does NOT create duplicate
     * allocated_listings rows.
     */
    @Test
    void shouldNotDoubleBookWhenOverbookingAllowedAndSameRequestRepeated() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();

        // Sessions allow overbooking → availability check is bypassed.
        final String day1Anchor = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, true, 360);
        seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, true, 360);

        final Response first = callCrown(day1Anchor, CENTRE_A, ANCHOR_MONDAY, 720, hearingId);
        assertThat(first.getStatus(), is(OK.getStatusCode()));
        assertThat("first call writes 2 allocated_listings",
                databaseReader.allocatedListings().size(), is(2));

        final Response second = callCrown(day1Anchor, CENTRE_A, ANCHOR_MONDAY, 720, hearingId);
        assertThat(second.getStatus(), is(OK.getStatusCode()));
        // Idempotent on (hearingId, courtScheduleId) — no new rows created.
        assertThat("second call with same hearing must NOT create duplicate allocated_listings even under overbooking",
                databaseReader.allocatedListings().size(), is(2));
    }

    // --- Gap #5 (rewritten for F1): no partial state on STRUCTURAL failure. Availability no
    // longer rejects (always-assign rule), but a run that is structurally incomplete — a missing
    // session day — still returns empty and must not leave partial allocated_listings behind. ---

    @Test
    void shouldNotWritePartialAllocatedListingsWhenRunIsStructurallyIncomplete() throws Exception {
        final String roomId = UUID.randomUUID().toString();

        // Only 2 of the 3 required consecutive days exist in the anchor's room — day 3 is missing.
        final String day1Anchor = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        final int allocatedListingsBefore = databaseReader.allocatedListings().size();

        final Response response = callCrown(day1Anchor, CENTRE_A, ANCHOR_MONDAY, 1080, UUID.randomUUID().toString());
        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat(extractCourtScheduleIds(body(response)), is(empty()));

        assertThat("no partial allocated_listings written when the run is structurally incomplete — count unchanged",
                databaseReader.allocatedListings().size(), is(allocatedListingsBefore));
    }

    // --- SPRDT-1475: every session of a multiday block shares one business type. Listing sends the
    // hearing's main courtroom with the anchor, so a same-start extension pins the tail to that room;
    // the pinned room must not lift the business-type constraint. ---

    @Test
    void shouldRejectExtendIntoPinnedRoomWhenItsTailSessionHasAnotherBusinessType() throws Exception {
        final String blockRoomId = UUID.randomUUID().toString();
        final String mainRoomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate day3 = ANCHOR_MONDAY.plusDays(2);

        final String day1Id = seedSession(ANCHOR_MONDAY, blockRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), blockRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        seedSession(day3, mainRoomId, BTY, CENTRE_A, OU_A, false, false, 360);
        databaseSeeder.insertAllocatedListing(allocatedListing(day1Id, hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(day2Id, hearingId, 360));

        final Response response = callCrown(day1Id, CENTRE_A, ANCHOR_MONDAY, day3, mainRoomId, 1080, hearingId);

        assertNoAvailabilityOn(response, day3);
        assertThat("the block keeps its two days — no tail row in another business type",
                bookedCourtScheduleIds(hearingId), containsInAnyOrder(day1Id, day2Id));
    }

    @Test
    void shouldExtendIntoPinnedRoomOnTheSessionOfTheBlocksBusinessType() throws Exception {
        final String blockRoomId = UUID.randomUUID().toString();
        final String mainRoomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate day3 = ANCHOR_MONDAY.plusDays(2);

        final String day1Id = seedSession(ANCHOR_MONDAY, blockRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), blockRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        // The main courtroom runs both business types on day 3; only the BTX session may be booked.
        seedSession(day3, mainRoomId, BTY, CENTRE_A, OU_A, false, false, 360);
        final String day3SameTypeId = seedSession(day3, mainRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        databaseSeeder.insertAllocatedListing(allocatedListing(day1Id, hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(day2Id, hearingId, 360));

        final Response response = callCrown(day1Id, CENTRE_A, ANCHOR_MONDAY, day3, mainRoomId, 1080, hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat(extractCourtScheduleIds(body(response)), contains(day1Id, day2Id, day3SameTypeId));
        final List<AllocatedListing> rows = databaseReader.allocatedListings().stream()
                .filter(al -> hearingId.equals(al.getHearingId()))
                .collect(Collectors.toList());
        assertThat(rows.stream().map(AllocatedListing::getCourtScheduleId).collect(Collectors.toList()),
                containsInAnyOrder(day1Id, day2Id, day3SameTypeId));
        assertThat("every day of the block has the block's business type",
                rows.stream().map(AllocatedListing::getRotaBusinessType).collect(Collectors.toList()),
                containsInAnyOrder(BTX_2, BTX_2, BTX_2));
    }

    // A non-sitting day added then removed again on update-hearing-for-listing: the block lost its
    // middle day's row in between, so the same-start, same-end resize must book the missing day
    // back rather than answer NO_CHANGE (STE ccm-22 hearing 78460625: Thu, Fri, Mon).
    @Test
    void shouldBookBackTheMissingMiddleDayWhenTheRequestedWindowIsUnchanged() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate thursday = ANCHOR_MONDAY.plusDays(3);
        final LocalDate friday = ANCHOR_MONDAY.plusDays(4);
        final LocalDate monday = ANCHOR_MONDAY.plusDays(7);

        final String thursdayId = seedSession(thursday, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String fridayId = seedSession(friday, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String mondayId = seedSession(monday, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        databaseSeeder.insertAllocatedListing(allocatedListing(thursdayId, hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(mondayId, hearingId, 360));

        final Response response = callCrown(thursdayId, CENTRE_A, thursday, monday, roomId, 1080, hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat(extractCourtScheduleIds(body(response)), contains(thursdayId, fridayId, mondayId));
        assertThat("the missing Friday is booked; the weekend is not a gap",
                bookedCourtScheduleIds(hearingId), containsInAnyOrder(thursdayId, fridayId, mondayId));
    }

    // SPRDT-1795: the same when two non-sitting days of a 5-day block are removed at once — both
    // missing days are booked back in one search.
    @Test
    void shouldBookBackEveryMissingDayWhenTwoNonSittingDaysAreRemoved() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();
        final List<String> weekIds = new java.util.ArrayList<>();
        for (int day = 0; day < 5; day++) {
            weekIds.add(seedSession(ANCHOR_MONDAY.plusDays(day), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360));
        }
        databaseSeeder.insertAllocatedListing(allocatedListing(weekIds.get(0), hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(weekIds.get(2), hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(weekIds.get(4), hearingId, 360));

        final Response response = callCrown(weekIds.get(0), CENTRE_A, ANCHOR_MONDAY, ANCHOR_MONDAY.plusDays(4), roomId, 1800, hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat(extractCourtScheduleIds(body(response)), contains(weekIds.toArray(new String[0])));
        assertThat("the missing Tuesday and Thursday are booked", bookedCourtScheduleIds(hearingId),
                containsInAnyOrder(weekIds.toArray(new String[0])));
    }

    // SPRDT-1795 end to end, through the calls listing makes for each update-hearing-for-listing:
    // book Thu/Fri/Mon, make Friday non-sitting, then remove the non-sitting day again.
    @Test
    void shouldKeepOrBookBackTheNonSittingDaysSessionAcrossTheUpdateHearingCalls() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate thursday = ANCHOR_MONDAY.plusDays(3);
        final LocalDate monday = ANCHOR_MONDAY.plusDays(7);
        final String thursdayId = seedSession(thursday, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String fridayId = seedSession(ANCHOR_MONDAY.plusDays(4), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String mondayId = seedSession(monday, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        assertThat(callCrown(thursdayId, CENTRE_A, thursday, monday, roomId, 1080, hearingId).getStatus(), is(OK.getStatusCode()));
        assertThat(bookedCourtScheduleIds(hearingId), containsInAnyOrder(thursdayId, fridayId, mondayId));

        // Friday made non-sitting, listing as fixed: the re-list names Friday's session too, so it stays booked.
        assertThat(callCrown(thursdayId, CENTRE_A, thursday, monday, roomId, 1080, hearingId).getStatus(), is(OK.getStatusCode()));
        assertThat(listHearingInSessions(hearingId, thursdayId, fridayId, mondayId).getStatus(), is(OK.getStatusCode()));
        assertThat("the non-sitting day's booking is kept", bookedCourtScheduleIds(hearingId),
                containsInAnyOrder(thursdayId, fridayId, mondayId));

        // A re-list from a listing build without that fix leaves Friday out and releases its booking.
        assertThat(listHearingInSessions(hearingId, thursdayId, mondayId).getStatus(), is(OK.getStatusCode()));
        assertThat(bookedCourtScheduleIds(hearingId), containsInAnyOrder(thursdayId, mondayId));

        // Non-sitting day removed: the unchanged window books Friday back.
        final Response response = callCrown(thursdayId, CENTRE_A, thursday, monday, roomId, 1080, hearingId);
        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat(extractCourtScheduleIds(body(response)), contains(thursdayId, fridayId, mondayId));
        assertThat(bookedCourtScheduleIds(hearingId), containsInAnyOrder(thursdayId, fridayId, mondayId));
    }

    @Test
    void shouldNotMoveBlockOntoARunThatChangesBusinessTypeAfterTheNewAnchor() throws Exception {
        final String blockRoomId = UUID.randomUUID().toString();
        final String newRoomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate newMonday = ANCHOR_MONDAY.plusWeeks(1);

        final String day1Id = seedSession(ANCHOR_MONDAY, blockRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), blockRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        databaseSeeder.insertAllocatedListing(allocatedListing(day1Id, hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(day2Id, hearingId, 360));
        // New anchor is BTX, but the room's next day only runs BTY — not a valid 2-day run.
        final String newAnchorId = seedSession(newMonday, newRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        seedSession(newMonday.plusDays(1), newRoomId, BTY, CENTRE_A, OU_A, false, false, 360);

        final Response response = callCrown(newAnchorId, CENTRE_A, newMonday, 720, hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat("no run crosses a business-type boundary", extractCourtScheduleIds(body(response)), is(empty()));
        assertThat("the existing block is left intact", bookedCourtScheduleIds(hearingId), containsInAnyOrder(day1Id, day2Id));
    }

    // --- SPRDT-1572 issue 1: a Court Calendar convert of an ALLOCATED hearing anchored on a session of
    // another business type that has no day-2 session. Listing sends the main courtroom; a 200-empty
    // answer made listing write one room-less draft day with the whole block's minutes. ---

    @Test
    void shouldReject422AndKeepTheBookingWhenAnAllocatedHearingIsConvertedOntoAnAnchorWithoutARun() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate day2 = ANCHOR_MONDAY.plusDays(1);

        final String bookedId = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        seedSession(day2, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String otherTypeAnchorId = seedSession(ANCHOR_MONDAY, roomId, BTY, CENTRE_A, OU_A, false, false, 360);
        databaseSeeder.insertAllocatedListing(allocatedListing(bookedId, hearingId, 60));

        final Response response = callCrown(otherTypeAnchorId, CENTRE_A, ANCHOR_MONDAY, day2, roomId, 720, hearingId);

        assertNoAvailabilityOn(response, day2);
        assertThat("the single-day booking is untouched", bookedCourtScheduleIds(hearingId), contains(bookedId));
    }

    @Test
    void shouldReject422WhenAnAllocatedHearingIsMovedToANewStartWithoutAnyRun() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate newMonday = ANCHOR_MONDAY.plusWeeks(1);

        final String day1Id = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        databaseSeeder.insertAllocatedListing(allocatedListing(day1Id, hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(day2Id, hearingId, 360));
        final String newAnchorId = seedSession(newMonday, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        final Response response = callCrown(newAnchorId, CENTRE_A, newMonday, newMonday.plusDays(1), roomId, 720, hearingId);

        assertNoAvailabilityOn(response, newMonday.plusDays(1));
        assertThat("the existing block is left intact", bookedCourtScheduleIds(hearingId), containsInAnyOrder(day1Id, day2Id));
    }

    // --- SPRDT-1539: a request without an anchor that names a courtroom stays in that courtroom ---

    @Test
    void shouldBookTheNamedCourtRoomWhenARequestWithoutAnAnchorNamesOne() throws Exception {
        final String centre = "centre-" + UUID.randomUUID();
        final List<String> rooms = sortedRoomIds(2);
        final String otherRoom = rooms.get(0);   // the centre-wide search takes the first room by id
        final String namedRoom = rooms.get(1);
        final String hearingId = UUID.randomUUID().toString();
        seedSession(ANCHOR_MONDAY, otherRoom, BTX_2, centre, OU_A, false, false, 360);
        seedSession(ANCHOR_MONDAY.plusDays(1), otherRoom, BTX_2, centre, OU_A, false, false, 360);
        final String namedDay1 = seedSession(ANCHOR_MONDAY, namedRoom, BTX_2, centre, OU_A, false, false, 360);
        final String namedDay2 = seedSession(ANCHOR_MONDAY.plusDays(1), namedRoom, BTX_2, centre, OU_A, false, false, 360);

        final Response response = postCrown(noAnchorPayload(centre, ANCHOR_MONDAY, ANCHOR_MONDAY.plusDays(1), namedRoom, 720), hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat(extractCourtScheduleIds(body(response)), contains(namedDay1, namedDay2));
        assertThat(bookedCourtScheduleIds(hearingId), containsInAnyOrder(namedDay1, namedDay2));
    }

    @Test
    void shouldMoveAnAllocatedBlockIntoTheNamedCourtRoomWhenARequestWithoutAnAnchorChangesItsStart() throws Exception {
        final String centre = "centre-" + UUID.randomUUID();
        final List<String> rooms = sortedRoomIds(3);
        final String otherRoom = rooms.get(0);
        final String namedRoom = rooms.get(1);
        final String heldRoom = rooms.get(2);
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate newMonday = ANCHOR_MONDAY.plusWeeks(1);
        final String heldDay1 = seedSession(ANCHOR_MONDAY, heldRoom, BTX_2, centre, OU_A, false, false, 360);
        final String heldDay2 = seedSession(ANCHOR_MONDAY.plusDays(1), heldRoom, BTX_2, centre, OU_A, false, false, 360);
        databaseSeeder.insertAllocatedListing(allocatedListing(heldDay1, hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(heldDay2, hearingId, 360));
        seedSession(newMonday, otherRoom, BTX_2, centre, OU_A, false, false, 360);
        seedSession(newMonday.plusDays(1), otherRoom, BTX_2, centre, OU_A, false, false, 360);
        final String namedDay1 = seedSession(newMonday, namedRoom, BTX_2, centre, OU_A, false, false, 360);
        final String namedDay2 = seedSession(newMonday.plusDays(1), namedRoom, BTX_2, centre, OU_A, false, false, 360);

        final Response response = postCrown(noAnchorPayload(centre, newMonday, newMonday.plusDays(1), namedRoom, 720), hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat(bookedCourtScheduleIds(hearingId), containsInAnyOrder(namedDay1, namedDay2));
    }

    @Test
    void shouldReject422AndKeepTheBlockWhenTheNamedCourtRoomHasOnlyDraftSessionsForAMoveWithoutAnAnchor() throws Exception {
        final String centre = "centre-" + UUID.randomUUID();
        final List<String> rooms = sortedRoomIds(3);
        final String otherRoom = rooms.get(0);
        final String namedRoom = rooms.get(1);
        final String heldRoom = rooms.get(2);
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate newMonday = ANCHOR_MONDAY.plusWeeks(1);
        final String heldDay1 = seedSession(ANCHOR_MONDAY, heldRoom, BTX_2, centre, OU_A, false, false, 360);
        final String heldDay2 = seedSession(ANCHOR_MONDAY.plusDays(1), heldRoom, BTX_2, centre, OU_A, false, false, 360);
        databaseSeeder.insertAllocatedListing(allocatedListing(heldDay1, hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(heldDay2, hearingId, 360));
        seedSession(newMonday, otherRoom, BTX_2, centre, OU_A, false, false, 360);
        seedSession(newMonday.plusDays(1), otherRoom, BTX_2, centre, OU_A, false, false, 360);
        seedSession(newMonday, namedRoom, BTX_2, centre, OU_A, true, false, 360);
        seedSession(newMonday.plusDays(1), namedRoom, BTX_2, centre, OU_A, true, false, 360);

        final Response response = postCrown(noAnchorPayload(centre, newMonday, newMonday.plusDays(1), namedRoom, 720), hearingId);

        assertNoAvailabilityOn(response, newMonday, newMonday.plusDays(1));
        assertThat("the allocated block is left intact", bookedCourtScheduleIds(hearingId), containsInAnyOrder(heldDay1, heldDay2));
    }

    // --- SPRDT-1572 issue 2 (Option B, pending business approval): the extend tail follows the
    // court-calendar always-assign rule; a full tail session is booked beyond its capacity. ---

    @Test
    void shouldExtendOntoAFullTailSessionWhenOverbookingIsDisallowed() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate day3 = ANCHOR_MONDAY.plusDays(2);

        final String day1Id = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String fullDay3Id = seedSession(day3, roomId, BTX_2, CENTRE_A, OU_A, false, false, 359);
        databaseSeeder.insertAllocatedListing(allocatedListing(day1Id, hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(day2Id, hearingId, 360));

        final Response response = callCrown(day1Id, CENTRE_A, ANCHOR_MONDAY, day3, roomId, 1080, hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat(extractCourtScheduleIds(body(response)), contains(day1Id, day2Id, fullDay3Id));
        assertThat(bookedCourtScheduleIds(hearingId), containsInAnyOrder(day1Id, day2Id, fullDay3Id));
    }

    // --- SPRDT-1572 / LPT-2608: a CROWN multiday block books duration-based AD sessions only. ---

    @Test
    void shouldRejectExtendWhenTheOnlyTailSessionIsSlotBased() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();
        final LocalDate day3 = ANCHOR_MONDAY.plusDays(2);

        final String day1Id = seedSession(ANCHOR_MONDAY, roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        final String day2Id = seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        seedSlotBasedSession(day3, roomId);
        databaseSeeder.insertAllocatedListing(allocatedListing(day1Id, hearingId, 360));
        databaseSeeder.insertAllocatedListing(allocatedListing(day2Id, hearingId, 360));

        final Response response = callCrown(day1Id, CENTRE_A, ANCHOR_MONDAY, day3, roomId, 1080, hearingId);

        assertNoAvailabilityOn(response, day3);
        assertThat(bookedCourtScheduleIds(hearingId), containsInAnyOrder(day1Id, day2Id));
    }

    @Test
    void shouldNotBookAMultiDayRunAnchoredOnASlotBasedSession() throws Exception {
        final String roomId = UUID.randomUUID().toString();
        final String hearingId = UUID.randomUUID().toString();

        final String slotBasedAnchorId = seedSlotBasedSession(ANCHOR_MONDAY, roomId);
        seedSession(ANCHOR_MONDAY.plusDays(1), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);
        seedSession(ANCHOR_MONDAY.plusDays(2), roomId, BTX_2, CENTRE_A, OU_A, false, false, 360);

        final Response response = callCrown(slotBasedAnchorId, CENTRE_A, ANCHOR_MONDAY, 720, hearingId);

        assertThat(response.getStatus(), is(OK.getStatusCode()));
        assertThat("no run starts on (or slides past) a slot-based anchor", extractCourtScheduleIds(body(response)), is(empty()));
        assertThat(bookedCourtScheduleIds(hearingId), is(empty()));
    }

    // --- Gap #8: required-field validation enforced at the RAML/schema layer ---

    @ParameterizedTest(name = "shouldReturn400 when required field {0} is missing")
    @ValueSource(strings = {"courtCentreId", "hearingDate"})
    void shouldReturn400WhenRequiredFieldIsMissing(final String fieldToOmit) {
        final String hearingId = UUID.randomUUID().toString();
        final JsonObject full = Json.createObjectBuilder()
                .add("courtCentreId", CENTRE_A)
                .add("hearingDate", ANCHOR_MONDAY.toString())
                .add("durationInMinutes", 1080)
                .add(COURT_SCHEDULE_ID, UUID.randomUUID().toString())
                .build();
        final JsonObjectBuilder b = Json.createObjectBuilder();
        full.forEach((k, v) -> {
            if (!k.equals(fieldToOmit)) {
                b.add(k, v);
            }
        });

        final Response response = postCommand("/hearings/" + hearingId, ACCEPT, SYSTEM_USER_ID, b.build().toString());

        assertThat(response.getStatus(), is(BAD_REQUEST.getStatusCode()));
        assertThat("error payload should mention the missing field",
                response.readEntity(String.class), containsString(fieldToOmit));
    }

    // --- helpers ---

    private Response callCrown(final String anchorCourtScheduleId,
                               final String courtCentreId,
                               final LocalDate hearingDate,
                               final int durationInMinutes,
                               final String hearingId) {
        return postCrown(crownPayload(anchorCourtScheduleId, courtCentreId, hearingDate, durationInMinutes), hearingId);
    }

    /** The update-hearing-for-listing shape: anchor plus the requested window's endDate and the main courtroom. */
    private Response callCrown(final String anchorCourtScheduleId,
                               final String courtCentreId,
                               final LocalDate hearingDate,
                               final LocalDate endDate,
                               final String courtRoomId,
                               final int durationInMinutes,
                               final String hearingId) {
        return postCrown(crownPayload(anchorCourtScheduleId, courtCentreId, hearingDate, durationInMinutes)
                .add("endDate", endDate.toString())
                .add("courtRoomId", courtRoomId), hearingId);
    }

    private static JsonObjectBuilder crownPayload(final String anchorCourtScheduleId,
                                                  final String courtCentreId,
                                                  final LocalDate hearingDate,
                                                  final int durationInMinutes) {
        return basePayload(courtCentreId, hearingDate, durationInMinutes)
                .add(COURT_SCHEDULE_ID, anchorCourtScheduleId);
    }

    /** The update-hearing-for-listing shape without an anchor: window, total minutes and the main courtroom. */
    private static JsonObjectBuilder noAnchorPayload(final String courtCentreId, final LocalDate hearingDate,
                                                     final LocalDate endDate, final String courtRoomId,
                                                     final int durationInMinutes) {
        return basePayload(courtCentreId, hearingDate, durationInMinutes)
                .add("endDate", endDate.toString())
                .add("courtRoomId", courtRoomId);
    }

    private static JsonObjectBuilder basePayload(final String courtCentreId, final LocalDate hearingDate,
                                                 final int durationInMinutes) {
        return Json.createObjectBuilder()
                .add("courtCentreId", courtCentreId)
                .add("hearingDate", hearingDate.toString())
                .add("durationInMinutes", durationInMinutes);
    }

    /** Random room ids in ascending order, so a test controls which room the centre-wide search would pick. */
    private static List<String> sortedRoomIds(final int count) {
        return java.util.stream.Stream.generate(() -> UUID.randomUUID().toString()).limit(count).sorted().collect(Collectors.toList());
    }

    private Response postCrown(final JsonObjectBuilder payload, final String hearingId) {
        return postCommand("/hearings/" + hearingId, ACCEPT, SYSTEM_USER_ID, payload.build().toString());
    }

    /** list.hearings-in-sessions for one hearing: listing's re-list, which replaces the hearing's allocation. */
    private Response listHearingInSessions(final String hearingId, final String... courtScheduleIds) {
        final jakarta.json.JsonArrayBuilder sessions = Json.createArrayBuilder();
        for (final String courtScheduleId : courtScheduleIds) {
            sessions.add(Json.createObjectBuilder()
                    .add(COURT_SCHEDULE_ID, courtScheduleId)
                    .add("durationInMinutes", 360));
        }
        final String payload = Json.createObjectBuilder()
                .add("hearingSlots", Json.createArrayBuilder().add(Json.createObjectBuilder()
                        .add("hearingId", hearingId)
                        .add("courtScheduleIds", sessions)))
                .build().toString();
        return postCommand("/hearings", "application/vnd.courtscheduler.list.hearings-in-sessions+json", SYSTEM_USER_ID, payload);
    }

    private List<String> bookedCourtScheduleIds(final String hearingId) {
        return databaseReader.allocatedListings().stream()
                .filter(al -> hearingId.equals(al.getHearingId()))
                .map(AllocatedListing::getCourtScheduleId)
                .collect(Collectors.toList());
    }

    private static String body(final Response response) {
        return response.readEntity(String.class);
    }

    private static void assertNoAvailabilityOn(final Response response, final LocalDate... unavailableDates) {
        assertThat(response.getStatus(), is(422));
        final JsonObject error = createReader(new StringReader(body(response))).readObject();
        assertThat(error.getString("errorCode"), is("NO_AVAILABILITY"));
        assertThat(error.getJsonArray("unavailableDates").getValuesAs(jakarta.json.JsonString.class).stream()
                        .map(jakarta.json.JsonString::getString).collect(Collectors.toList()),
                contains(java.util.Arrays.stream(unavailableDates).map(LocalDate::toString).toArray(String[]::new)));
    }

    private static List<String> extractCourtScheduleIds(final String payload) {
        final JsonObject json = createReader(new StringReader(payload)).readObject();
        if (!json.containsKey("sessions") || json.isNull("sessions")) {
            return List.of();
        }
        final JsonArray arr = json.getJsonArray("sessions");
        return arr.getValuesAs(JsonObject.class).stream()
                .map(o -> o.getString(COURT_SCHEDULE_ID))
                .collect(Collectors.toList());
    }

    /**
     * Insert a court_schedule row and return its id. Sessions default to {@code court_session=AD}
     * (the value the multiday SQL filters on) and {@code active=true}.
     */
    private String seedSession(final LocalDate sessionDate,
                               final String courtRoomId,
                               final String businessType,
                               final String courtHouseId,
                               final String ouCode,
                               final boolean isDraft,
                               final boolean overbookingAllowed,
                               final int maxDuration) throws java.sql.SQLException {
        return seedSession(sessionDate, courtRoomId, businessType, courtHouseId, ouCode, isDraft, overbookingAllowed,
                maxDuration, false);
    }

    /** A FINAL slot-based AD session of business type BTX at centre A. */
    private String seedSlotBasedSession(final LocalDate sessionDate, final String courtRoomId) throws java.sql.SQLException {
        return seedSession(sessionDate, courtRoomId, BTX_2, CENTRE_A, OU_A, false, false, 360, true);
    }

    private String seedSession(final LocalDate sessionDate,
                               final String courtRoomId,
                               final String businessType,
                               final String courtHouseId,
                               final String ouCode,
                               final boolean isDraft,
                               final boolean overbookingAllowed,
                               final int maxDuration,
                               final boolean slotBased) throws java.sql.SQLException {
        final String id = UUID.randomUUID().toString();
        final Instant sessionStart = sessionDate.atTime(10, 0).toInstant(ZoneOffset.UTC);
        final Instant sessionEnd = sessionDate.atTime(17, 0).toInstant(ZoneOffset.UTC);

        final CourtSchedule cs = new CourtSchedule();
        cs.setCourtScheduleId(id);
        cs.setListingProfileId(UUID.randomUUID().toString());
        cs.setOuCode(ouCode);
        cs.setCourtRoomId(courtRoomId);
        cs.setCourtRoomNumber(1);
        cs.setCourtHouseId(courtHouseId);
        cs.setCourtHouseName("Test Court");
        cs.setCourtRoomName("Room 1");
        cs.setOperationalUnit(ouCode);
        cs.setBusinessType(businessType);
        cs.setPanel("Adult");
        cs.setCourtSession("AD");
        cs.setActive(true);
        cs.setSlotBased(slotBased);
        cs.setSessionDate(sessionDate);
        cs.setMaxSlots(0);
        cs.setMaxDuration(maxDuration);
        cs.setAvailableSlots(0);
        cs.setAvailableDuration(maxDuration);
        cs.setSupportAdSplit(false);
        cs.setMaxAdMorningDuration(maxDuration / 2);
        cs.setMaxAdAfternoonDuration(maxDuration / 2);
        cs.setSessionStartTime(sessionStart);
        cs.setSessionEndTime(sessionEnd);
        cs.setNationalBreakTime(sessionStart);
        cs.setIsOverbookingAllowed(overbookingAllowed);
        cs.setIsDraft(isDraft);
        cs.setJurisdiction("CROWN");
        cs.setTotalBookedMorning(0);
        cs.setTotalBookedAfternoon(0);
        cs.setTotalBooked(0);

        databaseSeeder.insertCourtSchedule(cs);
        return id;
    }

    private static AllocatedListing allocatedListing(final String courtScheduleId,
                                                     final String hearingId,
                                                     final int duration) {
        final AllocatedListing al = new AllocatedListing();
        al.setId(UUID.randomUUID().toString());
        al.setCourtScheduleId(courtScheduleId);
        al.setBookingId(UUID.randomUUID().toString());
        al.setHearingId(hearingId);
        al.setOucode(OU_A);
        al.setCourtRoomId(1);
        al.setRotaBusinessType(BTX_2);
        al.setDuration(duration);
        al.setHearingStartTime(Instant.now());
        return al;
    }

    /** Days from today (inclusive of today if today is Monday) until the next Monday. */
    private static long daysUntilNextMonday() {
        final int dow = LocalDate.now().getDayOfWeek().getValue(); // 1=Mon..7=Sun
        return (8 - dow) % 7;
    }
}
