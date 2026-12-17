package uk.gov.moj.cpp.courtscheduler.api.service;

import static java.util.UUID.randomUUID;
import static java.util.stream.Collectors.toMap;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import uk.gov.moj.cpp.courtscheduler.api.validator.ProvisionalBookingApiValidator;
import uk.gov.moj.cpp.courtscheduler.api.validator.ValidationException;
import uk.gov.moj.cpp.courtscheduler.exception.ConfirmedBookingExistsException;
import uk.gov.moj.cpp.courtscheduler.openapi.model.ProvisionalBookingSlots;
import uk.gov.moj.cpp.courtscheduler.openapi.model.ProvisionalSlot;
import uk.gov.moj.cpp.courtscheduler.exception.NoCapacityException;
import uk.gov.moj.cpp.courtscheduler.persist.entity.BookingLog;
import uk.gov.moj.cpp.courtscheduler.persist.entity.BookingState;
import uk.gov.moj.cpp.courtscheduler.persist.entity.AllocatedListing;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtScheduleJudiciary;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtScheduleJudiciaryKey;
import uk.gov.moj.cpp.courtscheduler.persist.entity.ProvisionalBooking;
import uk.gov.moj.cpp.courtscheduler.persist.entity.ProvisionalBookingKey;
import uk.gov.moj.cpp.courtscheduler.repository.AllocatedListingRepository;
import uk.gov.moj.cpp.courtscheduler.repository.BookingLogRepository;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;
import uk.gov.moj.cpp.courtscheduler.repository.ProvisionalBookingRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProvisionalBookingServiceTest {
    private static final String CS_1 = "cs-1";
    private static final String CS_2 = "cs-2";
    private static final String CS_3 = "cs-3";
    private static final String BOOKINGID = "bookingId";
    private static final String BK_1 = "bk-1";
    private static final String BK_A = "bk-a";
    private static final String BK_B = "bk-b";
    private static final String BK_C = "bk-c";
    private static final String PROVISIONALSLOTS = "provisionalSlots";
    private static final String COURTSCHEDULEID = "courtScheduleId";
    private static final String LEGACY_BK = "legacy-bk";
    private static final String BK_LIVE = "bk-live";
    private static final String BOOKINGS = "bookings";
    private static final String STATUS = "status";
    private static final String STATUS_RESERVED = "RESERVED";
    private static final String SAFETOSHARE = "safeToShare";
    private static final String BK_GONE = "bk-gone";
    private static final String STATUS_NOT_FOUND = "NOT_FOUND";
    private static final String BK_SHARED = "bk-shared";
    private static final String BK_BOTH = "bk-both";
    private static final String STATUS_EXPIRED = "EXPIRED";
    private static final String BK_FULL = "bk-full";
    private static final String BK_RACE = "bk-race";
    private static final String BK_NPE = "bk-npe";
    private static final String FAILED_BOOKINGS = "failedBookings";
    private static final String ERROR = "error";

    private static final String JUDICIARIES = "judiciaries";
    private static final String IS_BENCH_CHAIRMAN = "isBenchChairman";
    private static final String IS_DEPUTY = "isDeputy";

    @InjectMocks
    private ProvisionalBookingService provisionalBookingService;

    @Mock
    private ReservationService reservationService;

    @Mock
    private ProvisionalBookingRepository provisionalBookingRepository;

    // Used from Task 6 onwards; declared here so the class is stable across tasks.
    @Mock
    private AllocatedListingRepository allocatedListingRepository;

    @Mock
    private CourtScheduleRepository courtScheduleRepository;

    @Mock
    private BookingLogRepository bookingLogRepository;

    @Mock
    private ProvisionalBookingApiValidator provisionalBookingApiValidator;

    @Test
    @SuppressWarnings("unchecked")
    void shouldReserveEverySlotUnderOneBookingIdInASingleReservationCall() {
        // CRITICAL 1: every slot of a booking shares the minted bookingId as its hearing_id, and
        // saveBookedSlots opens with a hearing-wide release on that key. Reserving slot by slot
        // therefore released the booking's own earlier slots — a 3-day pick held 1 day. The whole
        // booking must go to the reservation service in ONE list.
        when(reservationService.reserveAllUnderBooking(any(), anyList())).thenReturn("bk-used");

        final JsonObject response = provisionalBookingService.bookProvisionalSlots(slots(CS_1, CS_2, CS_3));

        assertThat(response.getString(BOOKINGID), is("bk-used"));

        final ArgumentCaptor<List<ProvisionalSlot>> captor = ArgumentCaptor.forClass(List.class);
        verify(reservationService, times(1)).reserveAllUnderBooking(any(), captor.capture());
        assertThat(captor.getValue().size(), is(3));
        assertThat(captor.getValue().stream().map(ProvisionalSlot::getCourtScheduleId).toList(),
                is(List.of(CS_1, CS_2, CS_3)));
        verify(provisionalBookingRepository, never()).saveProvisionalBooking(any(), anyString(), any());
    }

    // -----------------------------------------------------------------------
    // POST /unconfirmedBooking/bulk: each booking on its own, only failures reported.
    // -----------------------------------------------------------------------

    @Test
    void bulk_shouldReserveEveryBookingUnderItsOwnIdAndReportNoFailures() {
        when(provisionalBookingApiValidator.createProvisionalBookingValidation(any())).thenReturn(JsonValue.EMPTY_JSON_OBJECT);

        final JsonObject response = provisionalBookingService.bookProvisionalSlotsInBulk(
                List.of(booking(BK_A, CS_1, CS_2), booking(BK_B, CS_3)));

        assertThat(response.getJsonArray(FAILED_BOOKINGS).isEmpty(), is(true));
        final ArgumentCaptor<List<ProvisionalSlot>> captor = ArgumentCaptor.forClass(List.class);
        verify(reservationService).reserveAllUnderGivenBooking(eq(BK_A), captor.capture());
        // A booking's slots go over in ONE call: slot by slot would release its own earlier slots.
        assertThat(captor.getValue().size(), is(2));
        verify(reservationService).reserveAllUnderGivenBooking(eq(BK_B), anyList());
        verify(reservationService, never()).reserveAllUnderBooking(any(), anyList());
    }

    @Test
    void bulk_shouldReportOnlyTheBookingThatFailed_andStillReserveTheOthers() {
        when(provisionalBookingApiValidator.createProvisionalBookingValidation(any())).thenReturn(JsonValue.EMPTY_JSON_OBJECT);
        // lenient: strict stubs would throw PotentialStubbingProblem for bk-a and bk-c, which the
        // service - rightly - catches and reports as a failure.
        lenient().doThrow(new NoCapacityException("Could not reserve sessions for booking bk-b: full"))
                .when(reservationService).reserveAllUnderGivenBooking(eq(BK_B), anyList());

        final JsonObject response = provisionalBookingService.bookProvisionalSlotsInBulk(
                List.of(booking(BK_A, CS_1), booking(BK_B, CS_2), booking(BK_C, CS_3)));

        final JsonArray failed = response.getJsonArray(FAILED_BOOKINGS);
        assertThat(failed.size(), is(1));
        assertThat(failed.getJsonObject(0).getString(BOOKINGID), is(BK_B));
        assertThat(failed.getJsonObject(0).getString(ERROR), is("Could not reserve sessions for booking bk-b: full"));
        verify(reservationService).reserveAllUnderGivenBooking(eq(BK_A), anyList());
        verify(reservationService).reserveAllUnderGivenBooking(eq(BK_C), anyList());
    }

    @Test
    void bulk_shouldReportEveryBookingWithItsOwnReasonWhenAllFail() {
        when(provisionalBookingApiValidator.createProvisionalBookingValidation(any())).thenReturn(JsonValue.EMPTY_JSON_OBJECT);
        doThrow(new ConfirmedBookingExistsException("Booking bk-a already has a confirmed allocation"))
                .when(reservationService).reserveAllUnderGivenBooking(eq(BK_A), anyList());
        doThrow(new ValidationException(jakarta.json.Json.createObjectBuilder()
                .add("errorMessage", "Booking bk-b was released or has expired").build()))
                .when(reservationService).reserveAllUnderGivenBooking(eq(BK_B), anyList());
        doThrow(new IllegalStateException())
                .when(reservationService).reserveAllUnderGivenBooking(eq(BK_C), anyList());

        final JsonObject response = provisionalBookingService.bookProvisionalSlotsInBulk(
                List.of(booking(BK_A, CS_1), booking(BK_B, CS_2), booking(BK_C, CS_3)));

        final Map<String, String> errors = errorsByBookingId(response);
        assertThat(errors.size(), is(3));
        assertThat(errors.get(BK_A), is("Booking bk-a already has a confirmed allocation"));
        // The reason alone, without ResponseStatusException's "400 BAD_REQUEST" prefix.
        assertThat(errors.get(BK_B), is("Booking bk-b was released or has expired"));
        // Never an empty reason, even for an exception without a message.
        assertThat(errors.get(BK_C), is("IllegalStateException"));
    }

    @Test
    void bulk_shouldFailAnInvalidBookingWithoutReservingIt() {
        final ProvisionalBookingSlots invalid = booking("bk-bad");
        when(provisionalBookingApiValidator.createProvisionalBookingValidation(any())).thenReturn(JsonValue.EMPTY_JSON_OBJECT);
        when(provisionalBookingApiValidator.createProvisionalBookingValidation(invalid)).thenReturn(
                jakarta.json.Json.createObjectBuilder().add("errorMessage", "provisionalSlots cannot be null").build());

        final JsonObject response = provisionalBookingService.bookProvisionalSlotsInBulk(
                List.of(invalid, booking("bk-good", CS_1)));

        assertThat(errorsByBookingId(response), is(Map.of("bk-bad", "provisionalSlots cannot be null")));
        verify(reservationService, never()).reserveAllUnderGivenBooking(eq("bk-bad"), any());
        verify(reservationService).reserveAllUnderGivenBooking(eq("bk-good"), anyList());
    }

    private ProvisionalBookingSlots booking(final String bookingId, final String... courtScheduleIds) {
        final ProvisionalBookingSlots booking = slots(courtScheduleIds);
        booking.setBookingId(bookingId);
        return booking;
    }

    private static Map<String, String> errorsByBookingId(final JsonObject response) {
        return response.getJsonArray(FAILED_BOOKINGS).getValuesAs(JsonObject.class).stream()
                .collect(toMap(failed -> failed.getString(BOOKINGID), failed -> failed.getString(ERROR)));
    }

    /** POST /unconfirmedBooking/release: the release itself belongs to the reservation service. */
    @Test
    void shouldHandTheBookingIdsToReleaseToTheReservationService() {
        provisionalBookingService.releaseUnconfirmedBookings(List.of(BK_1, "bk-2"), null);

        verify(reservationService).releaseUnconfirmedBookings(List.of(BK_1, "bk-2"), BookingState.RELEASED);
    }

    @Test
    void shouldRecordADroppedLineAsDraftReleased() {
        provisionalBookingService.releaseUnconfirmedBookings(List.of(BK_1), "DROPPED_FROM_DRAFT");

        verify(reservationService).releaseUnconfirmedBookings(List.of(BK_1), BookingState.DRAFT_RELEASED);
    }

    @Test
    void shouldRecordASurplusHoldAsSurplusReleased() {
        provisionalBookingService.releaseUnconfirmedBookings(List.of(BK_1), "SURPLUS");

        verify(reservationService).releaseUnconfirmedBookings(List.of(BK_1), BookingState.SURPLUS_RELEASED);
    }

    @Test
    void shouldFailTheWholeBookingWhenAnySlotCannotBeHeld() {
        when(reservationService.reserveAllUnderBooking(any(), anyList())).thenThrow(new NoCapacityException("full"));

        assertThrows(NoCapacityException.class,
                () -> provisionalBookingService.bookProvisionalSlots(slots(CS_1, CS_2)));
    }

    /**
     * LPT-2592: the UI always sends the booking id the line already holds, and the reservation
     * decides whether it can be kept. The response must carry the id actually used - which may be
     * a fresh one - because the UI writes exactly that back onto the result line.
     */
    @Test
    void shouldPassTheSuppliedBookingIdOnAndReturnTheOneTheReservationUsed() {
        when(reservationService.reserveAllUnderBooking(eq("existing-booking-1"), anyList())).thenReturn("fresh-booking-2");
        final ProvisionalBookingSlots request = slots(CS_1);
        request.setBookingId("existing-booking-1");

        final JsonObject response = provisionalBookingService.bookProvisionalSlots(request);

        assertThat(response.getString(BOOKINGID), is("fresh-booking-2"));
        verify(reservationService).reserveAllUnderBooking(eq("existing-booking-1"), anyList());
    }

    @Test
    void shouldLeaveMintingToTheReservationWhenNoBookingIdIsSupplied() {
        when(reservationService.reserveAllUnderBooking(isNull(), anyList())).thenReturn("minted-1");

        final JsonObject response = provisionalBookingService.bookProvisionalSlots(slots(CS_1));

        assertThat(response.getString(BOOKINGID), is("minted-1"));
    }

    @Test
    void shouldReadSlotsFromReservationRows() {
        final CourtSchedule session = aCourtSchedule(CS_1);
        final AllocatedListing reservation = new AllocatedListing();
        reservation.setCourtScheduleId(CS_1);
        reservation.setBookingId(BK_1);
        reservation.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        when(allocatedListingRepository.findByBookingId(BK_1)).thenReturn(List.of(reservation));
        when(courtScheduleRepository.findBy(CS_1)).thenReturn(session);

        final JsonObject response = provisionalBookingService.fetchProvisionalSlots(BK_1);

        final JsonArray slots = response.getJsonArray(PROVISIONALSLOTS);
        assertThat(slots.size(), is(1));
        assertThat(slots.getJsonObject(0).getString(COURTSCHEDULEID), is(CS_1));
        assertThat(slots.getJsonObject(0).getString(BOOKINGID), is(BK_1));
    }

    @Test
    void shouldFallBackToLegacyProvisionalBookingWhenNoReservationExists() {
        when(allocatedListingRepository.findByBookingId(LEGACY_BK)).thenReturn(List.of());
        when(provisionalBookingRepository.findByBookingIdIn(List.of(LEGACY_BK)))
                .thenReturn(List.of(aLegacyProvisionalBooking(LEGACY_BK, "cs-9")));

        final JsonObject response = provisionalBookingService.fetchProvisionalSlots(LEGACY_BK);

        assertThat(response.getJsonArray(PROVISIONALSLOTS).size(), is(1));
        assertThat(response.getJsonArray(PROVISIONALSLOTS).getJsonObject(0).getString(COURTSCHEDULEID), is("cs-9"));
    }

    @Test
    void shouldReportABookingWithAReservationAsReserved() {
        final AllocatedListing reservation = new AllocatedListing();
        reservation.setCourtScheduleId(CS_1);
        reservation.setBookingId(BK_LIVE);
        reservation.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        when(allocatedListingRepository.findByBookingId(BK_LIVE)).thenReturn(List.of(reservation));

        final JsonObject booking = provisionalBookingService.getBookingStatus(List.of(BK_LIVE), false)
                .getJsonArray(BOOKINGS).getJsonObject(0);

        assertThat(booking.getString(STATUS), is(STATUS_RESERVED));
        assertThat(booking.getBoolean(SAFETOSHARE), is(true));
    }

    @Test
    void shouldReportAPurgedBookingAsNotFound() {
        when(allocatedListingRepository.findByBookingId(BK_GONE)).thenReturn(List.of());

        final JsonObject booking = provisionalBookingService.getBookingStatus(List.of(BK_GONE), false)
                .getJsonArray(BOOKINGS).getJsonObject(0);

        assertThat(booking.getString(STATUS), is(STATUS_NOT_FOUND));
        assertThat(booking.getBoolean(SAFETOSHARE), is(false));
    }

    /**
     * LPT-2752: a booking with nothing logged and a provisional_booking row was picked before
     * reserve-a-slot. It never held anything, so there is no lost hold to catch: LEGACY, safe to
     * share, and the share places it from that row as it always did. Blocking it stranded every
     * pre-go-live amendment approved after go-live.
     */
    @Test
    void shouldReportABookingWithOnlyALegacyRowAsLegacyAndSafeToShare() {
        when(allocatedListingRepository.findByBookingId(LEGACY_BK)).thenReturn(List.of());
        when(provisionalBookingRepository.existsByBookingId(LEGACY_BK)).thenReturn(true);

        final JsonObject booking = statusOf(LEGACY_BK, false);

        assertThat(booking.getString(STATUS), is("LEGACY"));
        assertThat(booking.getBoolean(SAFETOSHARE), is(true));
    }

    // The share check always asks with the flag: a legacy booking is not EXPIRED, so nothing is re-booked.
    @Test
    void shouldNotRebookALegacyBooking() {
        when(allocatedListingRepository.findByBookingId(LEGACY_BK)).thenReturn(List.of());
        when(provisionalBookingRepository.existsByBookingId(LEGACY_BK)).thenReturn(true);

        final JsonObject booking = statusOf(LEGACY_BK, true);

        assertThat(booking.getString(STATUS), is("LEGACY"));
        verify(reservationService, never()).rebookExpired(anyString());
    }

    // Anything the booking log says outranks the legacy row: a pre-go-live booking shared and since
    // released keeps answering from its log.
    @Test
    void shouldAnswerFromTheBookingLogBeforeLookingForALegacyRow() {
        when(allocatedListingRepository.findByBookingId(LEGACY_BK)).thenReturn(List.of());
        loggedAs(LEGACY_BK, BookingState.RELEASED);

        final JsonObject booking = statusOf(LEGACY_BK, false);

        assertThat(booking.getString(STATUS), is("RELEASED"));
        verify(provisionalBookingRepository, never()).existsByBookingId(anyString());
    }

    @Test
    void shouldReportAnAlreadySharedBookingAsSharedAndSafeToShare() {
        when(allocatedListingRepository.findByBookingId(BK_SHARED))
                .thenReturn(List.of(aConfirmedRowFor(BK_SHARED, "real-hearing-1")));

        final JsonObject booking = provisionalBookingService.getBookingStatus(List.of(BK_SHARED), false)
                .getJsonArray(BOOKINGS).getJsonObject(0);

        assertThat(booking.getString(STATUS), is("SHARED"));
        assertThat(booking.getBoolean(SAFETOSHARE), is(true));
    }

    @Test
    void shouldPreferTheReservationWhenABookingSomehowHasBoth() {
        final AllocatedListing reservation = new AllocatedListing();
        reservation.setCourtScheduleId(CS_1);
        reservation.setBookingId(BK_BOTH);
        reservation.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        // Both rows share one booking_id now - the confirmed listing from the first share, and a
        // fresh hold from a re-pick during the amendment - so a single lookup returns both and
        // expiresAt is the only thing that separates them.
        when(allocatedListingRepository.findByBookingId(BK_BOTH))
                .thenReturn(List.of(aConfirmedRowFor(BK_BOTH, "real-hearing-2"), reservation));

        final JsonObject booking = provisionalBookingService.getBookingStatus(List.of(BK_BOTH), false)
                .getJsonArray(BOOKINGS).getJsonObject(0);

        // RESERVED wins even though the confirmed row is listed first: while the clerk holds
        // capacity, reporting SHARED would wave a second share through against a live hold.
        assertThat(booking.getString(STATUS), is(STATUS_RESERVED));
        assertThat(booking.getBoolean(SAFETOSHARE), is(true));
    }

    // -----------------------------------------------------------------------
    // LPT-2611: with reserveIfExpired, a NOT_FOUND booking is re-booked if its session still has room
    // -----------------------------------------------------------------------

    @Test
    void withoutTheFlagAPurgedBookingStaysNotFoundAndIsNeverRebooked() {
        when(allocatedListingRepository.findByBookingId(BK_GONE)).thenReturn(List.of());

        final JsonObject booking = statusOf(BK_GONE, false);

        assertThat(booking.getString(STATUS), is(STATUS_NOT_FOUND));
        verify(reservationService, never()).rebookExpired(anyString());
    }

    @Test
    void withTheFlagARebookedBookingIsReportedRebookedAndSafeToShare() {
        when(allocatedListingRepository.findByBookingId(BK_GONE)).thenReturn(List.of());
        loggedAs(BK_GONE, BookingState.EXPIRED);
        when(reservationService.rebookExpired(BK_GONE)).thenReturn(true);

        final JsonObject booking = statusOf(BK_GONE, true);

        assertThat(booking.getString(STATUS), is("REBOOKED"));
        assertThat(booking.getBoolean(SAFETOSHARE), is(true));
    }

    @Test
    void withTheFlagABookingThatCannotBeRebookedStaysExpired() {
        when(allocatedListingRepository.findByBookingId(BK_GONE)).thenReturn(List.of());
        loggedAs(BK_GONE, BookingState.EXPIRED);
        when(reservationService.rebookExpired(BK_GONE)).thenReturn(false);

        final JsonObject booking = statusOf(BK_GONE, true);

        assertThat(booking.getString(STATUS), is(STATUS_EXPIRED));
        assertThat(booking.getBoolean(SAFETOSHARE), is(false));
    }

    @Test
    void withTheFlagARefusedRebookStaysExpired() {
        when(allocatedListingRepository.findByBookingId(BK_FULL)).thenReturn(List.of());
        loggedAs(BK_FULL, BookingState.EXPIRED);
        when(reservationService.rebookExpired(BK_FULL)).thenThrow(new NoCapacityException("full"));

        final JsonObject booking = statusOf(BK_FULL, true);

        assertThat(booking.getString(STATUS), is(STATUS_EXPIRED));
        assertThat(booking.getBoolean(SAFETOSHARE), is(false));
    }

    // A double click: the other request re-booked it first, so this one's insert hits the unique
    // reservation index. The honest answer is whatever the booking is now.
    @Test
    void withTheFlagARebookThatLosesARaceReportsTheBookingAsItNowIs() {
        final AllocatedListing reservation = new AllocatedListing();
        reservation.setCourtScheduleId(CS_1);
        reservation.setBookingId(BK_RACE);
        reservation.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        when(allocatedListingRepository.findByBookingId(BK_RACE)).thenReturn(List.of(), List.of(reservation));
        loggedAs(BK_RACE, BookingState.EXPIRED);
        when(reservationService.rebookExpired(BK_RACE))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("allocated_listings_reservation_idx"));

        final JsonObject booking = statusOf(BK_RACE, true);

        assertThat(booking.getString(STATUS), is(STATUS_RESERVED));
        assertThat(booking.getBoolean(SAFETOSHARE), is(true));
    }

    // An unexpected failure re-booking one booking must not fail the whole call: listing would
    // then answer UNKNOWN (safe to share) for every booking, including one that is really gone.
    @Test
    void withTheFlagAnUnexpectedRebookFailureStillAnswersThatBookingsRealStatus() {
        when(allocatedListingRepository.findByBookingId(BK_NPE)).thenReturn(List.of());
        when(allocatedListingRepository.findByBookingId(BK_GONE)).thenReturn(List.of());
        loggedAs(BK_NPE, BookingState.EXPIRED);
        loggedAs(BK_GONE, BookingState.EXPIRED);
        when(reservationService.rebookExpired(BK_NPE)).thenThrow(new IllegalStateException("max_slot is null"));
        when(reservationService.rebookExpired(BK_GONE)).thenReturn(false);

        final JsonArray bookings = provisionalBookingService.getBookingStatus(List.of(BK_NPE, BK_GONE), true)
                .getJsonArray(BOOKINGS);

        assertThat(bookings.getJsonObject(0).getString(STATUS), is(STATUS_EXPIRED));
        assertThat(bookings.getJsonObject(1).getString(STATUS), is(STATUS_EXPIRED));
        assertThat(bookings.getJsonObject(1).getBoolean(SAFETOSHARE), is(false));
    }

    // The other click's re-book committed between this request's two reads: it no longer qualifies
    // (its latest event is REBOOKED), and the honest answer is that it is held.
    @Test
    void withTheFlagABookingAnotherRequestJustRebookedIsReportedAsItNowIs() {
        final AllocatedListing reservation = new AllocatedListing();
        reservation.setCourtScheduleId(CS_1);
        reservation.setBookingId(BK_RACE);
        reservation.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        when(allocatedListingRepository.findByBookingId(BK_RACE)).thenReturn(List.of(), List.of(reservation));
        loggedAs(BK_RACE, BookingState.EXPIRED);
        when(reservationService.rebookExpired(BK_RACE)).thenReturn(false);

        final JsonObject booking = statusOf(BK_RACE, true);

        assertThat(booking.getString(STATUS), is(STATUS_RESERVED));
    }

    // -----------------------------------------------------------------------
    // Without rows, the booking log says why - and so whether the share may go ahead
    // -----------------------------------------------------------------------

    // STE15, 2026-10-27, hearing 5c7b38f0: two lines picked one session, the share merged them and
    // progression released 4b778972 as surplus. The amended line still carried it, the gate asked,
    // and the share was refused - though progression places it from its own record.
    @Test
    void aBookingReleasedAsSurplusIsSafeToShare() {
        when(allocatedListingRepository.findByBookingId("4b778972")).thenReturn(List.of());
        loggedAs("4b778972", BookingState.SURPLUS_RELEASED);

        final JsonObject booking = statusOf("4b778972", true);

        assertThat(booking.getString(STATUS), is("SURPLUS"));
        assertThat(booking.getBoolean(SAFETOSHARE), is(true));
        verify(reservationService, never()).rebookExpired(anyString());
    }

    @Test
    void aBookingWhoseListingWasFreedIsSafeToShare() {
        when(allocatedListingRepository.findByBookingId("bk-unlisted")).thenReturn(List.of());
        loggedAs("bk-unlisted", BookingState.UNLISTED);

        final JsonObject booking = statusOf("bk-unlisted", true);

        assertThat(booking.getString(STATUS), is("UNLISTED"));
        assertThat(booking.getBoolean(SAFETOSHARE), is(true));
    }

    // Freed before UNLISTED was recorded: the log's last word is still CONFIRMED.
    @Test
    void aConfirmedBookingWithNoRowsLeftIsReportedUnlisted() {
        when(allocatedListingRepository.findByBookingId("bk-old")).thenReturn(List.of());
        loggedAs("bk-old", BookingState.CONFIRMED);

        final JsonObject booking = statusOf("bk-old", false);

        assertThat(booking.getString(STATUS), is("UNLISTED"));
        assertThat(booking.getBoolean(SAFETOSHARE), is(true));
    }

    @Test
    void withoutTheFlagAnExpiredBookingIsReportedExpiredAndNeverRebooked() {
        when(allocatedListingRepository.findByBookingId("bk-lapsed")).thenReturn(List.of());
        loggedAs("bk-lapsed", BookingState.EXPIRED);

        final JsonObject booking = statusOf("bk-lapsed", false);

        assertThat(booking.getString(STATUS), is(STATUS_EXPIRED));
        assertThat(booking.getBoolean(SAFETOSHARE), is(false));
        verify(reservationService, never()).rebookExpired(anyString());
    }

    @Test
    void aBookingReleasedForAnyOtherReasonIsReleasedAndNeverRebooked() {
        for (final BookingState released : List.of(BookingState.DRAFT_RELEASED, BookingState.RELEASED, BookingState.REPICK_RELEASED)) {
            final String bookingId = "bk-" + released;
            when(allocatedListingRepository.findByBookingId(bookingId)).thenReturn(List.of());
            loggedAs(bookingId, released);

            final JsonObject booking = statusOf(bookingId, true);

            assertThat(released.name(), booking.getString(STATUS), is("RELEASED"));
            assertThat(released.name(), booking.getBoolean(SAFETOSHARE), is(false));
        }
        verify(reservationService, never()).rebookExpired(anyString());
    }

    // The log says it is held, yet it has no rows: something removed them without logging, so
    // nothing is known about where it went.
    @Test
    void aBookingTheLogStillCallsHeldButWithNoRowsIsNotFound() {
        when(allocatedListingRepository.findByBookingId("bk-vanished")).thenReturn(List.of());
        loggedAs("bk-vanished", BookingState.RESERVED);

        final JsonObject booking = statusOf("bk-vanished", true);

        assertThat(booking.getString(STATUS), is(STATUS_NOT_FOUND));
        assertThat(booking.getBoolean(SAFETOSHARE), is(false));
        verify(reservationService, never()).rebookExpired(anyString());
    }

    private void loggedAs(final String bookingId, final BookingState state) {
        final AllocatedListing row = new AllocatedListing();
        row.setBookingId(bookingId);
        row.setCourtScheduleId(CS_1);
        when(bookingLogRepository.findLatestEvent(bookingId))
                .thenReturn(List.of(BookingLog.fromHold(randomUUID().toString(), state, row, Instant.now())));
    }

    @Test
    void withTheFlagAReservedOrSharedBookingIsNeverRebooked() {
        final AllocatedListing reservation = new AllocatedListing();
        reservation.setCourtScheduleId(CS_1);
        reservation.setBookingId(BK_LIVE);
        reservation.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        when(allocatedListingRepository.findByBookingId(BK_LIVE)).thenReturn(List.of(reservation));
        when(allocatedListingRepository.findByBookingId(BK_SHARED))
                .thenReturn(List.of(aConfirmedRowFor(BK_SHARED, "real-hearing-1")));

        final JsonArray bookings = provisionalBookingService.getBookingStatus(List.of(BK_LIVE, BK_SHARED), true)
                .getJsonArray(BOOKINGS);

        assertThat(bookings.getJsonObject(0).getString(STATUS), is(STATUS_RESERVED));
        assertThat(bookings.getJsonObject(1).getString(STATUS), is("SHARED"));
        verify(reservationService, never()).rebookExpired(anyString());
    }

    private JsonObject statusOf(final String bookingId, final boolean reserveIfExpired) {
        return provisionalBookingService.getBookingStatus(List.of(bookingId), reserveIfExpired)
                .getJsonArray(BOOKINGS).getJsonObject(0);
    }

    private CourtSchedule aCourtSchedule(final String courtScheduleId) {
        final CourtSchedule courtSchedule = new CourtSchedule();
        courtSchedule.setCourtScheduleId(courtScheduleId);
        return courtSchedule;
    }

    private AllocatedListing aConfirmedRowFor(final String bookingId, final String realHearingId) {
        final AllocatedListing confirmed = new AllocatedListing();
        confirmed.setCourtScheduleId(CS_1);
        confirmed.setHearingId(realHearingId);
        confirmed.setBookingId(bookingId);
        confirmed.setExpiresAt(null);
        return confirmed;
    }

    private ProvisionalBooking aLegacyProvisionalBooking(final String bookingId, final String courtScheduleId) {
        return prepareProvisionalBooking(bookingId, courtScheduleId);
    }

    private ProvisionalBookingSlots slots(final String... courtScheduleIds) {
        final ProvisionalBookingSlots booking = new ProvisionalBookingSlots();
        booking.setProvisionalSlots(java.util.Arrays.stream(courtScheduleIds)
                .map(id -> new ProvisionalSlot()
                        .courtScheduleId(id)
                        .hearingStartTime("2026-10-14T10:00:00.000Z")
                        .duration(60))
                .toList());
        return booking;
    }

    @Test
     void shouldFetchProvisionalSlotsForMultipleBookingIdsWithSameCourtScheduleId() {
        final String bookingId1 = randomUUID().toString();
        final String bookingId2 = randomUUID().toString();
        final String courtScheduleId = randomUUID().toString();
        final String bookedSlots = bookingId1+","+bookingId2;
        final ProvisionalBooking provisionalBooking1 = prepareProvisionalBooking(bookingId1, courtScheduleId);
        final ProvisionalBooking provisionalBooking2 = prepareProvisionalBooking(bookingId2, courtScheduleId);
        final List<ProvisionalBooking> provisionalBookingList = new ArrayList<>();
        provisionalBookingList.add(provisionalBooking1);
        provisionalBookingList.add(provisionalBooking2);

        doReturn(provisionalBookingList).when(provisionalBookingRepository).findByBookingIdIn(anyList());

        final JsonObject actualProvisionalSlots = provisionalBookingService.fetchProvisionalSlots(bookedSlots);

        assertThat(actualProvisionalSlots.getJsonArray(PROVISIONALSLOTS), notNullValue());
        assertThat(actualProvisionalSlots.getJsonArray(PROVISIONALSLOTS).size(), is(2));

        final JsonValue provisionalSlot1 = actualProvisionalSlots.getJsonArray(PROVISIONALSLOTS).get(0);

        assertThat(provisionalSlot1, notNullValue());
        assertThat(provisionalSlot1.asJsonObject().getString(BOOKINGID), is(bookingId1));
        assertThat(provisionalSlot1.asJsonObject().getString(COURTSCHEDULEID), is(courtScheduleId));
        assertThat(provisionalSlot1.asJsonObject().get(JUDICIARIES).asJsonArray().size(), is(0));

        final JsonValue provisionalSlot2 = actualProvisionalSlots.getJsonArray(PROVISIONALSLOTS).get(1);

        assertThat(provisionalSlot2, notNullValue());
        assertThat(provisionalSlot2.asJsonObject().getString(BOOKINGID), is(bookingId2));
        assertThat(provisionalSlot2.asJsonObject().getString(COURTSCHEDULEID), is(courtScheduleId));
        assertThat(provisionalSlot2.asJsonObject().get(JUDICIARIES).asJsonArray().size(), is(0));
    }

    @Test
     void shouldFetchProvisionalSlots() {
        final String bookingId = randomUUID().toString();
        final String courtScheduleId = randomUUID().toString();
        final ProvisionalBooking provisionalBooking = prepareProvisionalBooking(bookingId, courtScheduleId);
        final List<ProvisionalBooking> provisionalBookingList = new ArrayList<>();
        provisionalBookingList.add(provisionalBooking);

        doReturn(provisionalBookingList).when(provisionalBookingRepository).findByBookingIdIn(anyList());

        final JsonObject actualProvisionalSlots = provisionalBookingService.fetchProvisionalSlots(bookingId);

        final JsonValue provisionalSlot = actualProvisionalSlots.getJsonArray(PROVISIONALSLOTS).get(0);

        assertThat(actualProvisionalSlots.getJsonArray(PROVISIONALSLOTS), notNullValue());
        assertThat(provisionalSlot, notNullValue());
        assertThat(provisionalSlot.asJsonObject().getString(BOOKINGID), is(bookingId));
        assertThat(provisionalSlot.asJsonObject().getString(COURTSCHEDULEID), is(courtScheduleId));
    }

    @Test
    void shouldLoadJudiciaryDataWhenListingProfilePresent() {
        final String bookingId = randomUUID().toString();
        final String courtScheduleId = randomUUID().toString();
        final String listingProfileId = randomUUID().toString();
        final String judiciaryId = randomUUID().toString();
        final String expectedEmail = "judge@example.com";

        final ProvisionalBooking provisionalBooking =
                prepareProvisionalBookingWithListingProfile(bookingId, courtScheduleId, listingProfileId);
        final CourtScheduleJudiciary judiciaryEntity =
                judiciaryEntity(courtScheduleId, judiciaryId, listingProfileId, expectedEmail, true, true);

        doReturn(List.of(provisionalBooking)).when(provisionalBookingRepository).findByBookingIdIn(anyList());
        doReturn(List.of(judiciaryEntity)).when(courtScheduleRepository)
                .getCourtScheduleJudiciariesForProvisionalBooking(anyList());

        final JsonObject actual = provisionalBookingService.fetchProvisionalSlots(bookingId);

        verify(courtScheduleRepository).getCourtScheduleJudiciariesForProvisionalBooking(anyList());
        assertThat(actual.getJsonArray(PROVISIONALSLOTS).size(), is(1));
        final JsonObject slot = actual.getJsonArray(PROVISIONALSLOTS).get(0).asJsonObject();
        assertThat(slot.getString(BOOKINGID), is(bookingId));
        assertThat(slot.getJsonArray(JUDICIARIES).size(), is(1));
        final JsonObject judiciary = slot.getJsonArray(JUDICIARIES).get(0).asJsonObject();
        assertThat(judiciary.getString("emailAddress"), is(expectedEmail));
        assertThat(judiciary.getBoolean(IS_BENCH_CHAIRMAN), is(true));
        assertThat(judiciary.getBoolean(IS_DEPUTY), is(true));
    }

    @Test
    void shouldMapEachJudiciaryWhenRepositoryReturnsSeveral() {
        final String bookingId = randomUUID().toString();
        final String courtScheduleId = randomUUID().toString();
        final String listingProfileId = randomUUID().toString();

        final ProvisionalBooking provisionalBooking =
                prepareProvisionalBookingWithListingProfile(bookingId, courtScheduleId, listingProfileId);
        final CourtScheduleJudiciary first =
                judiciaryEntity(courtScheduleId, randomUUID().toString(), listingProfileId, "first@example.com", true, false);
        final CourtScheduleJudiciary second =
                judiciaryEntity(courtScheduleId, randomUUID().toString(), listingProfileId, "second@example.com", false, true);

        doReturn(List.of(provisionalBooking)).when(provisionalBookingRepository).findByBookingIdIn(anyList());
        doReturn(List.of(first, second)).when(courtScheduleRepository)
                .getCourtScheduleJudiciariesForProvisionalBooking(anyList());

        final JsonObject actual = provisionalBookingService.fetchProvisionalSlots(bookingId);

        final JsonObject slot = actual.getJsonArray(PROVISIONALSLOTS).get(0).asJsonObject();
        assertThat(slot.getJsonArray(JUDICIARIES).size(), is(2));
        final Map<String, JsonObject> byEmail = slot.getJsonArray(JUDICIARIES).stream()
                .map(JsonValue::asJsonObject)
                .collect(toMap(judiciary -> judiciary.getString("emailAddress"), judiciary -> judiciary));
        assertThat(byEmail.get("first@example.com").getBoolean(IS_BENCH_CHAIRMAN), is(true));
        assertThat(byEmail.get("first@example.com").getBoolean(IS_DEPUTY), is(false));
        assertThat(byEmail.get("second@example.com").getBoolean(IS_BENCH_CHAIRMAN), is(false));
        assertThat(byEmail.get("second@example.com").getBoolean(IS_DEPUTY), is(true));
    }

    private static CourtScheduleJudiciary judiciaryEntity(
            final String courtScheduleId,
            final String judiciaryId,
            final String listingProfileId,
            final String email,
            final boolean benchChairman,
            final boolean deputy) {
        final CourtScheduleJudiciary entity = new CourtScheduleJudiciary();
        entity.setId(new CourtScheduleJudiciaryKey(courtScheduleId, judiciaryId));
        entity.setCourtListingProfileId(listingProfileId);
        entity.setEmail(email);
        entity.setRotaJudiciaryId(randomUUID().toString());
        entity.setTitle("Mr");
        entity.setForenames("Test");
        entity.setSurname("Judge");
        entity.setJudiciaryType("CIRCUIT_JUDGE");
        entity.setBenchChairman(benchChairman);
        entity.setDeputy(deputy);
        entity.setPosition("1");
        entity.setActive(true);
        return entity;
    }

    private ProvisionalBooking prepareProvisionalBookingWithListingProfile(
            final String bookingId, final String courtScheduleId, final String listingProfileId) {
        final ProvisionalBooking provisionalBooking = new ProvisionalBooking();
        final CourtSchedule courtSchedule = new CourtSchedule();
        courtSchedule.setCourtScheduleId(courtScheduleId);
        courtSchedule.setListingProfileId(listingProfileId);
        final ProvisionalBookingKey provisionalBookingKey = new ProvisionalBookingKey();
        provisionalBookingKey.setBookingId(bookingId);
        provisionalBookingKey.setCourtSchedule(courtSchedule);
        provisionalBooking.setProvisionalBookingKey(provisionalBookingKey);
        return provisionalBooking;
    }

    private ProvisionalBooking prepareProvisionalBooking(final String bookingId, final String courtScheduleId) {
        final ProvisionalBooking provisionalBooking = new ProvisionalBooking();
        final CourtSchedule courtSchedule = new CourtSchedule();
        courtSchedule.setCourtScheduleId(courtScheduleId);
        final ProvisionalBookingKey provisionalBookingKey = new ProvisionalBookingKey();
        provisionalBookingKey.setBookingId(bookingId);
        provisionalBookingKey.setCourtSchedule(courtSchedule);
        provisionalBooking.setProvisionalBookingKey(provisionalBookingKey);
        return provisionalBooking;
    }
}
