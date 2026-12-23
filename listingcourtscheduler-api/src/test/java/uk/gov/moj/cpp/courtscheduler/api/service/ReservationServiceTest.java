package uk.gov.moj.cpp.courtscheduler.api.service;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import uk.gov.moj.cpp.courtscheduler.api.validator.ValidationException;
import uk.gov.moj.cpp.courtscheduler.common.service.SessionsService;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedSlot;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtschedulerCreateUnconfirmedBookingsBulk;
import uk.gov.moj.cpp.courtscheduler.openapi.model.ProvisionalSlot;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Result;
import uk.gov.moj.cpp.courtscheduler.exception.ConfirmedBookingExistsException;
import uk.gov.moj.cpp.courtscheduler.exception.NoCapacityException;
import uk.gov.moj.cpp.courtscheduler.persist.entity.AllocatedListing;
import uk.gov.moj.cpp.courtscheduler.persist.entity.BookingState;
import uk.gov.moj.cpp.courtscheduler.persist.entity.BulkReservationRequest;
import uk.gov.moj.cpp.courtscheduler.repository.BookingLogRepository;
import uk.gov.moj.cpp.courtscheduler.repository.BulkReservationRequestRepository;
import uk.gov.moj.cpp.courtscheduler.repository.AllocatedListingRepository;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ReservationServiceTest {
    private static final String CS_1 = "cs-1";
    private static final String BK_1 = "bk-1";
    private static final String SUCCESS = "Success";
    private static final String HEARING_START_TIME = "2026-10-14T10:00:00.000Z";
    private static final String UNCHECKED = "unchecked";
    private static final String CS_2 = "cs-2";
    private static final String CS_3 = "cs-3";
    private static final String BK_2 = "bk-2";
    private static final String CS_A = "cs-a";
    private static final String CS_B = "cs-b";
    // Relative to today: rebookExpired refuses a session dated before today (UTC), so a fixed date
    // would turn these tests red the day after it.
    private static final java.time.Instant FUTURE_START =
            LocalDate.now(ZoneOffset.UTC).plusDays(7).atTime(10, 0).toInstant(ZoneOffset.UTC);

    private static final String SESSION_ID = CS_1;
    private static final String BOOKING_ID = BK_1;
    // CRA-468: reserveBulk fixtures
    private static final String BULK_REQUEST_ID = "bulk-request-1";
    private static final String BULK_SESSION_ID = "bulk-cs-1";
    private static final LocalDate BULK_SESSION_DATE = LocalDate.of(2026, 12, 22);
    private static final String BULK_START = "2026-12-22T10:00:00.000Z";
    private static final String BULK_OU_CODE = "B01LY00";
    // CRA-468: shared jurisdiction literal
    private static final String MAGISTRATES = "MAGISTRATES";

    @InjectMocks
    private ReservationService reservationService;

    @Mock
    private CourtScheduleRepository courtScheduleRepository;

    @Mock
    private AllocatedListingRepository allocatedListingRepository;

    @Mock
    private SessionsService sessionsService;

    @Mock
    private BookingLogRepository bookingLogRepository;

    // CRA-468
    @Mock
    private BulkReservationRequestRepository bulkReservationRequestRepository;

    // -----------------------------------------------------------------------
    // capacity must be enforced on reserve, not only at share time
    // -----------------------------------------------------------------------

    @Test
    void shouldRejectAReservationWhenTheSessionIsFull() {
        // validator reports the session cannot take it
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(sessionsService.validateSessionAvailabilityListMode(List.of(SESSION_ID), 60))
                .thenReturn(Optional.of("One or more schedules are no longer available, please reschedule your hearing"));

        final NoCapacityException thrown = assertThrows(NoCapacityException.class,
                () -> reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60))));

        assertThat(thrown.getMessage(), containsString("no longer available"));
        verify(courtScheduleRepository, never()).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    @Test
    void shouldReserveWhenTheSessionHasCapacity() {
        // validator reports no problem
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(sessionsService.validateSessionAvailabilityListMode(List.of(SESSION_ID), 60))
                .thenReturn(Optional.empty());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60)));

        verify(courtScheduleRepository).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    @Test
    void shouldAllowAnOverbookingExemptSessionToBeReservedWhenFull() {
        // the validator itself skips sessions whose isOverbookingAllowed is true, so it
        // reports no problem even at capacity — assert we do not add a second rule that
        // overrides that exemption
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(sessionsService.validateSessionAvailabilityListMode(List.of(SESSION_ID), 60))
                .thenReturn(Optional.empty());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60)));

        verify(courtScheduleRepository).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    @Test
    void shouldNotCountTheCallersOwnHoldAgainstItOnARePick() {
        // session at capacity, but every booked row belongs to THIS bookingId: the caller's own
        // existing hold on SESSION_ID is returned by findByBookingId, and the shared validator is
        // stubbed as if the session were still full — a naive implementation that always calls the
        // validator would reject this legal re-pick.
        givenSessionExists();
        final AllocatedListing ownExistingHold = new AllocatedListing();
        ownExistingHold.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        ownExistingHold.setCourtScheduleId(SESSION_ID);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of(ownExistingHold));
        // lenient: a correct implementation must not even call the validator for a session the
        // booking already holds, so this stub is deliberately allowed to go unused.
        lenient().when(sessionsService.validateSessionAvailabilityListMode(List.of(SESSION_ID), 60))
                .thenReturn(Optional.of("One or more schedules are no longer available, please reschedule your hearing"));
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60)));

        verify(courtScheduleRepository).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    @Test
    void shouldReserveWithTodaysExpiryAndUnconfirmedSource() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final AllocatedSlot slot = reservationService.reserve(SESSION_ID, BOOKING_ID, HEARING_START_TIME, 60);

        assertThat(slot, is(notNullValue()));
        assertThat(slot.getExpiresAt(), is(LocalDate.now(ZoneOffset.UTC)));
        assertThat(slot.getBookingId(), is(BOOKING_ID));
        assertThat("a reservation holds no hearing yet", slot.getHearingId(), is(nullValue()));
        assertThat(slot.getSource(), is("RESERVE_UNCONFIRMED_SLOT"));
    }

    // CRA-468: the capacity check and the write must not interleave with another hold on the same
    // session (single or bulk), so each requested session's hold lock is taken first.
    @Test
    void reserveAllLocksTheRequestedSessionsBeforeCheckingCapacity() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(sessionsService.validateSessionAvailabilityListMode(List.of(SESSION_ID), 60)).thenReturn(Optional.empty());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60)));

        final InOrder inOrder = inOrder(courtScheduleRepository, sessionsService);
        inOrder.verify(courtScheduleRepository).acquireHoldLock(CourtScheduleRepository.holdLockKey(SESSION_ID));
        inOrder.verify(sessionsService).validateSessionAvailabilityListMode(List.of(SESSION_ID), 60);
        inOrder.verify(courtScheduleRepository).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    // CRA-468: ascending key order, each once, so two holds sharing sessions cannot deadlock.
    @Test
    void reserveAllLocksEachRequestedSessionOnceInAscendingKeyOrder() {
        givenSessionsExist(CS_3, CS_1, CS_2);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.reserveAll(BOOKING_ID, List.of(
                slotRequest(CS_3, null), slotRequest(CS_1, null), slotRequest(CS_2, null), slotRequest(CS_1, null)));

        final InOrder inOrder = inOrder(courtScheduleRepository);
        Stream.of(CS_1, CS_2, CS_3).map(CourtScheduleRepository::holdLockKey).sorted()
                .forEach(key -> inOrder.verify(courtScheduleRepository).acquireHoldLock(key));
        verify(courtScheduleRepository, times(3)).acquireHoldLock(anyInt());
    }

    // The re-pick wipe used to be inherited: a reservation's hearing_id WAS the bookingId, so
    // saveBookedSlots' own hearing-wide release covered it. Reservations now live in booking_id,
    // so that release no longer sees them and reserveAll must ask for it explicitly. Without this
    // call a clerk changing their mind would hold BOTH sessions and the abandoned one would sit on
    // capacity until the 01:00 purge.
    @Test
    void shouldReleaseTheBookingsOwnUnconfirmedHoldsBeforeTakingTheNewOnes() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.reserve(SESSION_ID, BOOKING_ID, HEARING_START_TIME, 60);

        final InOrder inOrder = inOrder(courtScheduleRepository);
        inOrder.verify(courtScheduleRepository).releaseReservationsForBooking(BOOKING_ID);
        inOrder.verify(courtScheduleRepository)
                .saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    // The pipeline must not ALSO try its hearing-wide release: these rows carry no hearing_id, so
    // asking for it would at best do nothing and at worst release by a null key.
    @Test
    void shouldNotAskThePipelineForItsHearingWideRelease() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.reserve(SESSION_ID, BOOKING_ID, HEARING_START_TIME, 60);

        verify(courtScheduleRepository)
                .saveBookedSlots(anyList(), eq(false), eq(false), eq(false));
        verify(courtScheduleRepository, never()).releaseOldAllocatedListings(anyString());
    }

    @Test
    void shouldRejectWhenBookingAlreadyHasAConfirmedAllocation() {
        final AllocatedListing confirmed = new AllocatedListing();
        confirmed.setExpiresAt(null);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of(confirmed));

        assertThrows(ConfirmedBookingExistsException.class,
                () -> reservationService.reserve(SESSION_ID, BOOKING_ID, HEARING_START_TIME, 60));
    }

    @Test
    void shouldAllowReservingOverAnExistingUnconfirmedReservation() {
        givenSessionExists();
        final AllocatedListing existingReservation = new AllocatedListing();
        existingReservation.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of(existingReservation));
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final AllocatedSlot slot = reservationService.reserve(SESSION_ID, BOOKING_ID, HEARING_START_TIME, 60);

        assertThat(slot, is(notNullValue()));
        assertThat(slot.getExpiresAt(), is(LocalDate.now(ZoneOffset.UTC)));
    }

    // -----------------------------------------------------------------------
    // LPT-2592: courtscheduler, not the UI, decides whether a re-pick keeps its booking id.
    // Only a booking that is still nothing but unconfirmed holds is kept; anything else - already
    // confirmed, partly confirmed, released, expired, unknown - gets a fresh id.
    // -----------------------------------------------------------------------

    @Test
    void shouldKeepTheRequestedBookingIdWhileItIsStillAnUnconfirmedHold() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of(unconfirmedHold()));
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final String used = reservationService.reserveAllUnderBooking(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60)));

        assertThat(used, is(BOOKING_ID));
        // Keeping the id is what frees the abandoned session: its hold is released in the same call.
        verify(courtScheduleRepository).releaseReservationsForBooking(BOOKING_ID);
        assertThat(persistedBookingIds(), is(List.of(BOOKING_ID)));
    }

    @Test
    void shouldMintANewBookingIdRatherThanRefuseWhenTheRequestedOneIsConfirmed() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of(confirmedListing()));
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final String used = reservationService.reserveAllUnderBooking(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60)));

        assertThat(used, is(not(BOOKING_ID)));
        assertDoesNotThrow(() -> UUID.fromString(used));
        // The confirmed listing is a real hearing: nothing may be released under its id.
        verify(courtScheduleRepository, never()).releaseReservationsForBooking(BOOKING_ID);
        assertThat(persistedBookingIds(), is(List.of(used)));
    }

    /**
     * The case that matters most. A booking with no rows left was released - typically merged away
     * by a share - or expired. Progression may still have the old id on record against its old
     * session and never re-asks courtscheduler about an id it has seen, so reusing it would list
     * the re-picked hearing at the old session and strand the new hold.
     */
    @Test
    void shouldMintANewBookingIdWhenTheRequestedOneHasNoRowsLeft() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final String used = reservationService.reserveAllUnderBooking(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60)));

        assertThat(used, is(not(BOOKING_ID)));
        assertThat(persistedBookingIds(), is(List.of(used)));
    }

    @Test
    void shouldMintANewBookingIdWhenTheRequestedOneIsPartlyConfirmed() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of(unconfirmedHold(), confirmedListing()));
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final String used = reservationService.reserveAllUnderBooking(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60)));

        assertThat(used, is(not(BOOKING_ID)));
        verify(courtScheduleRepository, never()).releaseReservationsForBooking(BOOKING_ID);
    }

    @Test
    void shouldMintABookingIdWhenNoneIsRequested() {
        givenSessionExists();
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final String fromNull = reservationService.reserveAllUnderBooking(null, List.of(slotRequest(SESSION_ID, 60)));
        final String fromBlank = reservationService.reserveAllUnderBooking(" ", List.of(slotRequest(SESSION_ID, 60)));

        assertDoesNotThrow(() -> UUID.fromString(fromNull));
        assertDoesNotThrow(() -> UUID.fromString(fromBlank));
        assertThat(fromNull, is(not(fromBlank)));
    }

    private static AllocatedListing unconfirmedHold() {
        final AllocatedListing hold = new AllocatedListing();
        hold.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        return hold;
    }

    private static AllocatedListing confirmedListing() {
        final AllocatedListing confirmed = new AllocatedListing();
        confirmed.setExpiresAt(null);
        return confirmed;
    }

    @SuppressWarnings(UNCHECKED)
    private List<String> persistedBookingIds() {
        final ArgumentCaptor<List<AllocatedSlot>> captor = ArgumentCaptor.forClass(List.class);
        verify(courtScheduleRepository).saveBookedSlots(captor.capture(), anyBoolean(), anyBoolean(), anyBoolean());
        return captor.getValue().stream().map(AllocatedSlot::getBookingId).distinct().toList();
    }

    @Test
    void shouldThrowNoCapacityWhenPersistFails() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().success(false).msg("no capacity"));

        assertThrows(NoCapacityException.class,
                () -> reservationService.reserve(SESSION_ID, BOOKING_ID, HEARING_START_TIME, 60));
    }

    // -----------------------------------------------------------------------
    // CRITICAL 1: a booking's slots must be reserved in ONE saveBookedSlots call
    // -----------------------------------------------------------------------

    @Test
    @SuppressWarnings(UNCHECKED)
    void shouldReserveEverySlotOfABookingInASingleSaveBookedSlotsCall() {
        // Every slot of a booking is keyed on the same minted bookingId, and saveBookedSlots opens
        // with a hearing-wide release on that key. One call per slot therefore released the
        // booking's own earlier slots — a 3-slot pick ended up holding 1. Assert the whole booking
        // goes over in a single call.
        givenSessionsExist(CS_1, CS_2, CS_3);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final List<AllocatedSlot> reserved = reservationService.reserveAll(BOOKING_ID,
                List.of(slotRequest(CS_1, 60), slotRequest(CS_2, 60), slotRequest(CS_3, 60)));

        assertThat(reserved.size(), is(3));

        final ArgumentCaptor<List<AllocatedSlot>> captor = ArgumentCaptor.forClass(List.class);
        verify(courtScheduleRepository, times(1)).saveBookedSlots(captor.capture(), eq(false), eq(false), eq(false));
        final List<AllocatedSlot> persisted = captor.getValue();
        assertThat("the whole booking must go over in one call", persisted.size(), is(3));
        assertThat(persisted.stream().map(AllocatedSlot::getCourtScheduleId).toList(),
                is(List.of(CS_1, CS_2, CS_3)));
        persisted.forEach(slot -> {
            assertThat(slot.getBookingId(), is(BOOKING_ID));
        assertThat("a reservation holds no hearing yet", slot.getHearingId(), is(nullValue()));
            assertThat(slot.getExpiresAt(), is(LocalDate.now(ZoneOffset.UTC)));
            assertThat(slot.getSource(), is("RESERVE_UNCONFIRMED_SLOT"));
        });
    }

    @Test
    void shouldRunTheConfirmedAllocationGuardOnceForTheWholeBooking() {
        givenSessionsExist(CS_1, CS_2, CS_3);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.reserveAll(BOOKING_ID,
                List.of(slotRequest(CS_1, 60), slotRequest(CS_2, 60), slotRequest(CS_3, 60)));

        verify(allocatedListingRepository, times(1)).findByBookingId(BOOKING_ID);
    }

    @Test
    @SuppressWarnings(UNCHECKED)
    void shouldDeriveSlotBasedFromEachSlotsOwnSession() {
        // A booking can mix a slot-based session with a duration-based one; each row's isSlotBased
        // must come from its own session, not from the first one resolved.
        givenSlotBasedSession("cs-slot");
        givenDurationBasedSession("cs-duration");
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.reserveAll(BOOKING_ID, List.of(slotRequest("cs-slot", 60), slotRequest("cs-duration", 45)));

        final ArgumentCaptor<List<AllocatedSlot>> captor = ArgumentCaptor.forClass(List.class);
        verify(courtScheduleRepository).saveBookedSlots(captor.capture(), eq(false), eq(false), eq(false));
        assertThat(captor.getValue().get(0).getSlotBased(), is(true));
        assertThat(captor.getValue().get(1).getSlotBased(), is(false));
    }

    // -----------------------------------------------------------------------
    // I3: a duration-based session must not be held for zero minutes
    // -----------------------------------------------------------------------

    @Test
    void shouldRejectADurationBasedSessionWithNoDuration() {
        // duration is optional in the request schema. Coercing null to 0 wrote a row that
        // decremented available_duration by nothing at all: the hold existed but the session
        // stayed bookable, so another clerk could take it.
        givenDurationBasedSession(SESSION_ID);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());

        final ValidationException thrown = assertThrows(ValidationException.class,
                () -> reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, null))));

        assertThat(thrown.getErrors().getString("errorMessage").contains("duration is required"), is(true));
        verify(courtScheduleRepository, never()).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    @Test
    void shouldRejectADurationBasedSessionWithAZeroDuration() {
        givenDurationBasedSession(SESSION_ID);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());

        assertThrows(ValidationException.class,
                () -> reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 0))));

        verify(courtScheduleRepository, never()).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    @Test
    void shouldAllowASlotBasedSessionWithNoDuration() {
        // A slot-based session decrements available_slots by one; duration is irrelevant there,
        // so omitting it must stay legal.
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final List<AllocatedSlot> reserved =
                reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, null)));

        assertThat(reserved.size(), is(1));
    }

    // -----------------------------------------------------------------------
    // CROWN MULTI-DAY HOLD: a Crown multi-day pick reserves the WHOLE run immediately,
    // never only its anchor day — and never for lack of capacity (F1 court-calendar rule).
    // -----------------------------------------------------------------------

    @Test
    @SuppressWarnings(UNCHECKED)
    void shouldReserveTheWholeRunForACrownDurationBasedMultiDayPick() {
        // 1800 minutes / 360 = 5 days, 360 mins/day. Anchor is Monday; the run is Mon-Fri.
        final LocalDate monday = LocalDate.of(2026, 10, 12);
        givenCrownSession(SESSION_ID, monday, 360, 0);
        final List<CourtSchedule> run = crownConsecutiveRun(monday, 5, 360, 0);
        when(courtScheduleRepository.findConsecutiveSessions(SESSION_ID, 5)).thenReturn(run);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final List<AllocatedSlot> reserved =
                reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 1800)));

        assertThat(reserved.size(), is(5));
        reserved.forEach(slot -> {
            assertThat(slot.getBookingId(), is(BOOKING_ID));
        assertThat("a reservation holds no hearing yet", slot.getHearingId(), is(nullValue()));
            assertThat(slot.getExpiresAt(), is(LocalDate.now(ZoneOffset.UTC)));
            assertThat(slot.getSource(), is("RESERVE_UNCONFIRMED_SLOT"));
            assertThat(slot.getDuration(), is(360));
        });
        // never even consulted for a Crown multi-day run — capacity must never block it
        verify(sessionsService, never()).validateSessionAvailabilityListMode(anyList(), any());
    }

    @Test
    @SuppressWarnings(UNCHECKED)
    void shouldReserveTheWholeCrownRunInASingleSaveBookedSlotsCall() {
        // Guards the release-each-other trap: every day of the run must go over in ONE call,
        // since saveBookedSlots opens with a hearing-wide release keyed on the shared bookingId.
        final LocalDate monday = LocalDate.of(2026, 10, 12);
        givenCrownSession(SESSION_ID, monday, 360, 0);
        final List<CourtSchedule> run = crownConsecutiveRun(monday, 5, 360, 0);
        when(courtScheduleRepository.findConsecutiveSessions(SESSION_ID, 5)).thenReturn(run);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 1800)));

        final ArgumentCaptor<List<AllocatedSlot>> captor = ArgumentCaptor.forClass(List.class);
        verify(courtScheduleRepository, times(1)).saveBookedSlots(captor.capture(), eq(false), eq(false), eq(false));
        assertThat("the whole 5-day run must go over in one call", captor.getValue().size(), is(5));
    }

    @Test
    void shouldReserveTheWholeCrownRunEvenWhenOneDayIsFull() {
        // F1 court-calendar rule: capacity NEVER blocks a Crown multi-day reservation. One of the
        // 5 days is completely full (and not overbooking-exempt) — the run is still reserved whole.
        final LocalDate monday = LocalDate.of(2026, 10, 12);
        givenCrownSession(SESSION_ID, monday, 360, 0);
        final List<CourtSchedule> run = crownConsecutiveRun(monday, 5, 360, 0);
        run.get(2).setTotalBooked(360); // Wednesday: fully booked, overbooking not allowed
        when(courtScheduleRepository.findConsecutiveSessions(SESSION_ID, 5)).thenReturn(run);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final List<AllocatedSlot> reserved =
                reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 1800)));

        assertThat(reserved.size(), is(5));
        verify(courtScheduleRepository, times(1)).saveBookedSlots(anyList(), eq(false), eq(false), eq(false));
    }

    @Test
    void shouldThrowNoCapacityAndNeverSaveWhenTheCrownRunIsStructurallyImpossible() {
        // Only 3 sessions available where 5 are needed: a STRUCTURAL failure — the selector
        // returns empty, and NOTHING is persisted.
        final LocalDate monday = LocalDate.of(2026, 10, 12);
        givenCrownSession(SESSION_ID, monday, 360, 0);
        final List<CourtSchedule> shortRun = crownConsecutiveRun(monday, 3, 360, 0);
        when(courtScheduleRepository.findConsecutiveSessions(SESSION_ID, 5)).thenReturn(shortRun);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());

        assertThrows(NoCapacityException.class,
                () -> reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 1800))));

        verify(courtScheduleRepository, never()).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    @Test
    void shouldReserveExactlyOneSessionForASingleDayCrownRequestUnchanged() {
        // durationInMinutes == 360 (one court day): NOT multi-day, completely unaffected.
        givenCrownSession(SESSION_ID, LocalDate.of(2026, 10, 12), 360, 0);
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(sessionsService.validateSessionAvailabilityListMode(List.of(SESSION_ID), 360))
                .thenReturn(Optional.empty());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final List<AllocatedSlot> reserved =
                reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 360)));

        assertThat(reserved.size(), is(1));
        verify(courtScheduleRepository, never()).findConsecutiveSessions(anyString(), anyInt());
    }

    @Test
    void shouldNotExpandASlotBasedCrownSessionEvenIfADurationIsSent() {
        // Slot-based sessions are untouched by the Crown multi-day expansion, whatever duration
        // value happens to be present on the request.
        final CourtSchedule slotBasedCrown = crownSession(SESSION_ID, LocalDate.of(2026, 10, 12), 360, 0);
        slotBasedCrown.setSlotBased(true);
        when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(SESSION_ID))).thenReturn(List.of(slotBasedCrown));
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg(SUCCESS).success(true));

        final List<AllocatedSlot> reserved =
                reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 1800)));

        assertThat(reserved.size(), is(1));
        verify(courtScheduleRepository, never()).findConsecutiveSessions(anyString(), anyInt());
    }

    private void givenCrownSession(final String sessionId, final LocalDate date, final int maxDuration, final int totalBooked) {
        when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(sessionId)))
                .thenReturn(List.of(crownSession(sessionId, date, maxDuration, totalBooked)));
    }

    private static CourtSchedule crownSession(final String sessionId, final LocalDate date,
                                              final int maxDuration, final int totalBooked) {
        final CourtSchedule session = new CourtSchedule();
        session.setCourtScheduleId(sessionId);
        session.setActive(true);
        session.setOuCode("B01LY");
        session.setSessionDate(date);
        session.setSlotBased(false);
        session.setJurisdiction("CROWN");
        session.setMaxDuration(maxDuration);
        session.setTotalBooked(totalBooked);
        session.setOverbookingAllowed(false);
        return session;
    }

    /** Builds {@code count} consecutive-business-day CROWN sessions starting at {@code start}, ids cs-1..cs-N. */
    private static List<CourtSchedule> crownConsecutiveRun(final LocalDate start, final int count,
                                                           final int maxDuration, final int totalBooked) {
        final List<CourtSchedule> sessions = new java.util.ArrayList<>();
        LocalDate date = start;
        for (int i = 1; i <= count; i++) {
            sessions.add(crownSession("cs-" + i, date, maxDuration, totalBooked));
            date = uk.gov.moj.cpp.courtscheduler.common.utils.SessionAvailability.getNextBusinessDay(date);
        }
        return sessions;
    }

    private static ProvisionalSlot slotRequest(final String courtScheduleId, final Integer duration) {
        return new ProvisionalSlot()
                .courtScheduleId(courtScheduleId)
                .hearingStartTime(HEARING_START_TIME)
                .duration(duration);
    }

    // -----------------------------------------------------------------------
    // POST /unconfirmedBooking/release: release holds by booking id, and nothing else
    // -----------------------------------------------------------------------

    @Test
    void shouldReleaseEveryRequestedBookingInOneBatchCall() {
        reservationService.releaseUnconfirmedBookings(List.of(BK_1, BK_2), BookingState.DRAFT_RELEASED);

        verify(courtScheduleRepository, times(1)).releaseUnconfirmedReservations(Set.of(BK_1, BK_2), BookingState.DRAFT_RELEASED);
        verify(courtScheduleRepository, never()).releaseReservationsForBooking(anyString());
    }

    // Releasing the same booking twice is harmless (the second finds nothing), but a caller that
    // repeats an id is asking for one release, so the batch names it once.
    @Test
    void shouldNameARepeatedBookingIdOnlyOnce() {
        reservationService.releaseUnconfirmedBookings(List.of(BK_1, BK_2, BK_1), BookingState.DRAFT_RELEASED);

        verify(courtScheduleRepository).releaseUnconfirmedReservations(Set.of(BK_1, BK_2), BookingState.DRAFT_RELEASED);
    }

    // The safety property of the endpoint. releaseOldAllocatedListings is keyed on hearing_id and
    // deletes confirmed listings too; a booking release must never reach it, whatever id it is
    // handed - a caller that sends a hearing id by mistake must not unlist that hearing.
    @Test
    void shouldNeverUseTheHearingKeyedReleaseWhenReleasingBookings() {
        reservationService.releaseUnconfirmedBookings(List.of(BK_1, BK_2), BookingState.DRAFT_RELEASED);

        verify(courtScheduleRepository, never()).releaseOldAllocatedListings(anyString());
    }

    // -----------------------------------------------------------------------
    // LPT-2611: every reservation and re-pick release is recorded in the booking log
    // -----------------------------------------------------------------------

    @Test
    void reserveAllLogsTheRepickReleaseThenTheNewHold() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(sessionsService.validateSessionAvailabilityListMode(List.of(SESSION_ID), 60)).thenReturn(Optional.empty());
        final AllocatedListing abandoned = hold("cs-old");
        when(courtScheduleRepository.releaseReservationsForBooking(BOOKING_ID)).thenReturn(List.of(abandoned));
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg(SUCCESS).success(true));
        final AllocatedListing taken = hold(SESSION_ID);
        when(allocatedListingRepository.findUnconfirmedByBookingIds(List.of(BOOKING_ID))).thenReturn(List.of(taken));

        reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60)));

        final InOrder inOrder = inOrder(bookingLogRepository, courtScheduleRepository);
        inOrder.verify(bookingLogRepository).record(BookingState.REPICK_RELEASED, List.of(abandoned));
        inOrder.verify(courtScheduleRepository).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
        inOrder.verify(bookingLogRepository).record(BookingState.RESERVED, List.of(taken));
    }

    @Test
    void reserveAllLogsNoHoldWhenTheSaveFails() {
        givenSessionExists();
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(sessionsService.validateSessionAvailabilityListMode(List.of(SESSION_ID), 60)).thenReturn(Optional.empty());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg("full").success(false));

        assertThrows(NoCapacityException.class,
                () -> reservationService.reserveAll(BOOKING_ID, List.of(slotRequest(SESSION_ID, 60))));

        verify(bookingLogRepository, never()).record(eq(BookingState.RESERVED), anyCollection());
    }

    // -----------------------------------------------------------------------
    // LPT-2611: re-booking an expired booking from its booking log
    // -----------------------------------------------------------------------


    @Test
    void rebookReplaysTheExpiredRowsUnderTheSameBookingId() {
        givenSessionsExist(CS_A, CS_B);
        when(bookingLogRepository.findLatestEvent(BOOKING_ID))
                .thenReturn(List.of(logged(BookingState.EXPIRED, CS_A, FUTURE_START, 30), logged(BookingState.EXPIRED, CS_B, FUTURE_START, 30)));
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(sessionsService.validateSessionAvailabilityListMode(anyList(), any())).thenReturn(Optional.empty());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg(SUCCESS).success(true));
        final List<AllocatedListing> retaken = List.of(hold(CS_A), hold(CS_B));
        when(allocatedListingRepository.findUnconfirmedByBookingIds(List.of(BOOKING_ID))).thenReturn(retaken);

        final boolean rebooked = reservationService.rebookExpired(BOOKING_ID);

        assertThat(rebooked, is(true));
        final ArgumentCaptor<List<AllocatedSlot>> slots = ArgumentCaptor.forClass(List.class);
        verify(courtScheduleRepository).saveBookedSlots(slots.capture(), anyBoolean(), anyBoolean(), anyBoolean());
        assertThat(slots.getValue().stream().map(AllocatedSlot::getCourtScheduleId).toList(), is(List.of(CS_A, CS_B)));
        slots.getValue().forEach(slot -> assertThat(slot.getBookingId(), is(BOOKING_ID)));
        verify(bookingLogRepository).record(BookingState.REBOOKED, retaken);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = BookingState.class, mode = org.junit.jupiter.params.provider.EnumSource.Mode.EXCLUDE, names = "EXPIRED")
    void rebookRefusesABookingWhoseLatestEventIsNotAnExpiry(final BookingState latest) {
        when(bookingLogRepository.findLatestEvent(BOOKING_ID)).thenReturn(List.of(logged(latest, CS_A, FUTURE_START, 30)));

        assertThat(reservationService.rebookExpired(BOOKING_ID), is(false));
        verify(courtScheduleRepository, never()).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    @Test
    void rebookRefusesABookingWithNothingLogged() {
        when(bookingLogRepository.findLatestEvent(BOOKING_ID)).thenReturn(List.of());

        assertThat(reservationService.rebookExpired(BOOKING_ID), is(false));
    }

    @Test
    void rebookRefusesASessionThatHasAlreadyHappened() {
        when(bookingLogRepository.findLatestEvent(BOOKING_ID))
                .thenReturn(List.of(logged(BookingState.EXPIRED, CS_A, java.time.Instant.now().minus(1, java.time.temporal.ChronoUnit.DAYS), 30)));

        assertThat(reservationService.rebookExpired(BOOKING_ID), is(false));
        verify(courtScheduleRepository, never()).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    // Thrown, not swallowed: the caller's transaction boundary has to see it to roll back.
    @Test
    void rebookLetsACapacityRefusalPropagate() {
        givenSessionsExist(CS_A);
        when(bookingLogRepository.findLatestEvent(BOOKING_ID)).thenReturn(List.of(logged(BookingState.EXPIRED, CS_A, FUTURE_START, 30)));
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(sessionsService.validateSessionAvailabilityListMode(List.of(CS_A), 30)).thenReturn(Optional.of("full"));

        assertThrows(NoCapacityException.class, () -> reservationService.rebookExpired(BOOKING_ID));
        verify(bookingLogRepository, never()).record(eq(BookingState.REBOOKED), anyCollection());
    }

    @Test
    void rebookKeepsTheOriginalHearingStartTime() {
        givenSessionsExist(CS_A);
        when(bookingLogRepository.findLatestEvent(BOOKING_ID)).thenReturn(List.of(logged(BookingState.EXPIRED, CS_A, FUTURE_START, 30)));
        when(allocatedListingRepository.findByBookingId(BOOKING_ID)).thenReturn(List.of());
        when(sessionsService.validateSessionAvailabilityListMode(anyList(), any())).thenReturn(Optional.empty());
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg(SUCCESS).success(true));

        reservationService.rebookExpired(BOOKING_ID);

        final ArgumentCaptor<List<AllocatedSlot>> slots = ArgumentCaptor.forClass(List.class);
        verify(courtScheduleRepository).saveBookedSlots(slots.capture(), anyBoolean(), anyBoolean(), anyBoolean());
        // saveAllocatedListing turns this string back into the row's instant the same way
        assertThat(uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.toExactTimestamp(slots.getValue().get(0).getHearingStartTime()).toInstant(),
                is(FUTURE_START));
    }

    private static uk.gov.moj.cpp.courtscheduler.persist.entity.BookingLog logged(final BookingState action, final String courtScheduleId,
                                                                                  final java.time.Instant hearingStartTime, final int duration) {
        final AllocatedListing row = hold(courtScheduleId);
        row.setHearingStartTime(hearingStartTime);
        row.setDuration(duration);
        return uk.gov.moj.cpp.courtscheduler.persist.entity.BookingLog.fromHold("event-1", action, row, java.time.Instant.now());
    }

    private static AllocatedListing hold(final String courtScheduleId) {
        final AllocatedListing row = new AllocatedListing();
        row.setId(UUID.randomUUID().toString());
        row.setBookingId(BOOKING_ID);
        row.setCourtScheduleId(courtScheduleId);
        return row;
    }

    private void givenSessionsExist(final String... sessionIds) {
        for (final String sessionId : sessionIds) {
            givenSlotBasedSession(sessionId);
        }
    }

    private void givenSlotBasedSession(final String sessionId) {
        when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(sessionId)))
                .thenReturn(List.of(session(sessionId, true)));
    }

    private void givenDurationBasedSession(final String sessionId) {
        when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(sessionId)))
                .thenReturn(List.of(session(sessionId, false)));
    }

    private static CourtSchedule session(final String sessionId, final boolean slotBased) {
        final CourtSchedule session = new CourtSchedule();
        session.setCourtScheduleId(sessionId);
        session.setActive(true);
        session.setOuCode("B01LY");
        session.setSessionDate(LocalDate.of(2026, 10, 14));
        session.setSlotBased(slotBased);
        return session;
    }

    private void givenSessionExists() {
        givenSlotBasedSession(SESSION_ID);
    }

    // -----------------------------------------------------------------------
    // CRA-468: reserveBulk (POST /unconfirmedBookings/bulk)
    // -----------------------------------------------------------------------

    @Test
    void bulkGrantsEveryRequestedSlotWhenTheSessionHasRoomAndBuildsEachHoldLikeASingleReserve() {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSlotSession(false, false);
        givenBulkClaimAndLock(session);
        when(sessionsService.bookableCount(session, null)).thenReturn(60);
        givenBulkWritesSucceed();

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(null, 50));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.GRANTED));
        assertThat(outcome.bookingIds(), hasSize(50));
        final List<AllocatedSlot> holds = capturedBulkHolds();
        assertThat(holds, hasSize(50));
        assertThat(new HashSet<>(holds.stream().map(AllocatedSlot::getBookingId).toList()), hasSize(50));
        for (final AllocatedSlot hold : holds) {
            assertDoesNotThrow(() -> UUID.fromString(hold.getBookingId()));
            assertThat(hold.getCourtScheduleId(), is(BULK_SESSION_ID));
            assertThat(hold.getOuCode(), is(BULK_OU_CODE));
            assertThat(hold.getSessionDate(), is(BULK_SESSION_DATE.toString()));
            assertThat(hold.getHearingStartTime(), is(BULK_START));
            assertThat(hold.getSource(), is(ReservationService.SOURCE_RESERVE_UNCONFIRMED_SLOT));
            assertThat(hold.getExpiresAt(), is(LocalDate.now(ZoneOffset.UTC)));
            assertThat(hold.getSlotBased(), is(true));
            assertThat(hold.getDuration(), is(0));
        }
        assertThat(outcome.bookingIds(), is(holds.stream().map(AllocatedSlot::getBookingId).toList()));
        verify(courtScheduleRepository).saveBookedSlots(anyList(), eq(false), eq(false), eq(false));
    }

    @Test
    void bulkGrantsOnlyWhatIsFreeWhenTheSessionFillsUp() {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSlotSession(false, false);
        givenBulkClaimAndLock(session);
        when(sessionsService.bookableCount(session, null)).thenReturn(30);
        givenBulkWritesSucceed();

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(null, 50));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.GRANTED));
        assertThat(outcome.bookingIds(), hasSize(30));
        assertThat(capturedBulkHolds(), hasSize(30));
    }

    @Test
    void bulkOnAFullSessionIsRefusedAndForgetsTheClaimWithoutWritingAnything() {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSlotSession(false, false);
        givenBulkClaimAndLock(session);
        when(sessionsService.bookableCount(session, null)).thenReturn(0);
        when(bulkReservationRequestRepository.releaseClaim(BULK_REQUEST_ID)).thenReturn(1);

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(null, 5));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.SESSION_FULL));
        assertThat(outcome.bookingIds(), hasSize(0));
        verify(bulkReservationRequestRepository).releaseClaim(BULK_REQUEST_ID);
        verifyNothingBulkWritten();
    }

    @Test
    void bulkReplayWithTheSameBodyAnswersTheStoredIdsInStoredOrderAndHoldsNothing() {
        final CourtschedulerCreateUnconfirmedBookingsBulk request = bulkRequest(null, 3);
        when(bulkReservationRequestRepository.claim(eq(BULK_REQUEST_ID), eq(BULK_SESSION_ID), anyString())).thenReturn(0);
        when(bulkReservationRequestRepository.findById(BULK_REQUEST_ID))
                .thenReturn(Optional.of(storedBulk(ReservationService.fingerprintOf(request), "id-c,id-a,id-b")));

        final BulkReservationOutcome outcome = reservationService.reserveBulk(request);

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.REPLAYED));
        assertThat(outcome.bookingIds(), contains("id-c", "id-a", "id-b"));
        verify(courtScheduleRepository, never()).acquireHoldLock(anyInt());
        verify(courtScheduleRepository, never()).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
        verify(bulkReservationRequestRepository, never()).releaseClaim(anyString());
    }

    @Test
    void bulkReplayOfARecordWithoutIdsFailsRatherThanAnsweringNoIds() {
        final CourtschedulerCreateUnconfirmedBookingsBulk request = bulkRequest(null, 3);
        when(bulkReservationRequestRepository.claim(eq(BULK_REQUEST_ID), eq(BULK_SESSION_ID), anyString())).thenReturn(0);
        when(bulkReservationRequestRepository.findById(BULK_REQUEST_ID))
                .thenReturn(Optional.of(storedBulk(ReservationService.fingerprintOf(request), null)));

        assertThrows(IllegalStateException.class, () -> reservationService.reserveBulk(request));
        verify(courtScheduleRepository, never()).acquireHoldLock(anyInt());
    }

    @Test
    void bulkReplayWhoseRecordCannotBeReadFails() {
        when(bulkReservationRequestRepository.claim(eq(BULK_REQUEST_ID), eq(BULK_SESSION_ID), anyString())).thenReturn(0);
        when(bulkReservationRequestRepository.findById(BULK_REQUEST_ID)).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class, () -> reservationService.reserveBulk(bulkRequest(null, 3)));
        verify(courtScheduleRepository, never()).acquireHoldLock(anyInt());
    }

    @Test
    void bulkReuseOfARequestIdWithADifferentBodyIsRefusedAndTouchesNothing() {
        final CourtschedulerCreateUnconfirmedBookingsBulk request = bulkRequest(null, 3);
        when(bulkReservationRequestRepository.claim(eq(BULK_REQUEST_ID), eq(BULK_SESSION_ID), anyString())).thenReturn(0);
        when(bulkReservationRequestRepository.findById(BULK_REQUEST_ID))
                .thenReturn(Optional.of(storedBulk(ReservationService.fingerprintOf(bulkRequest(null, 4)), "id-a")));

        final BulkReservationOutcome outcome = reservationService.reserveBulk(request);

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.REQUEST_ID_REUSED));
        verify(courtScheduleRepository, never()).acquireHoldLock(anyInt());
        verify(bulkReservationRequestRepository, never()).releaseClaim(anyString());
        verifyNothingBulkWritten();
    }

    @Test
    void bulkOnAMissingSessionIsNotAvailable() {
        when(bulkReservationRequestRepository.claim(eq(BULK_REQUEST_ID), eq(BULK_SESSION_ID), anyString())).thenReturn(1);
        when(courtScheduleRepository.findById(BULK_SESSION_ID)).thenReturn(Optional.empty());
        when(bulkReservationRequestRepository.releaseClaim(BULK_REQUEST_ID)).thenReturn(1);

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(null, 3));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.SESSION_NOT_AVAILABLE));
        verify(bulkReservationRequestRepository).releaseClaim(BULK_REQUEST_ID);
        verifyNothingBulkWritten();
    }

    @Test
    void bulkOnAnInactiveSessionIsNotAvailable() {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSlotSession(false, false);
        session.setActive(false);
        givenBulkClaimAndLock(session);
        when(bulkReservationRequestRepository.releaseClaim(BULK_REQUEST_ID)).thenReturn(1);

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(null, 3));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.SESSION_NOT_AVAILABLE));
        verify(bulkReservationRequestRepository).releaseClaim(BULK_REQUEST_ID);
        verify(sessionsService, never()).bookableCount(any(), any());
        verifyNothingBulkWritten();
    }

    @Test
    void bulkOnAnOverbookableSessionGrantsEverySlotWithoutCountingCapacity() {
        givenBulkClaimAndLock(bulkSlotSession(true, false));
        givenBulkWritesSucceed();

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(null, 10));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.GRANTED));
        assertThat(outcome.bookingIds(), hasSize(10));
        verify(sessionsService, never()).bookableCount(any(), any());
    }

    @Test
    void bulkOnADurationBasedSessionGrantsWhatFitsWithTheRequestedDuration() {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkDurationSession(MAGISTRATES, false, false);
        givenBulkClaimAndLock(session);
        when(sessionsService.bookableCount(session, 60)).thenReturn(6);
        givenBulkWritesSucceed();

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(60, 10));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.GRANTED));
        final List<AllocatedSlot> holds = capturedBulkHolds();
        assertThat(holds, hasSize(6));
        holds.forEach(hold -> {
            assertThat(hold.getDuration(), is(60));
            assertThat(hold.getSlotBased(), is(false));
        });
    }

    @Test
    void bulkOnADurationBasedSessionWithoutADurationIsInvalid() {
        givenBulkClaimAndLock(bulkDurationSession(MAGISTRATES, false, false));
        when(bulkReservationRequestRepository.releaseClaim(BULK_REQUEST_ID)).thenReturn(1);

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(null, 3));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.INVALID));
        assertThat(outcome.detail(), is("duration is required and must be greater than zero for duration-based session " + BULK_SESSION_ID));
        verify(bulkReservationRequestRepository).releaseClaim(BULK_REQUEST_ID);
        verifyNothingBulkWritten();
    }

    @Test
    void bulkOnACrownSessionOverOneCourtDayIsInvalid() {
        givenBulkClaimAndLock(bulkDurationSession("CROWN", false, false));
        when(bulkReservationRequestRepository.releaseClaim(BULK_REQUEST_ID)).thenReturn(1);

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(400, 3));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.INVALID));
        assertThat(outcome.detail(), containsString("multi-day"));
        verify(bulkReservationRequestRepository).releaseClaim(BULK_REQUEST_ID);
        verifyNothingBulkWritten();
    }

    @Test
    void bulkWithAStartTimeOnAnotherDateThanTheSessionIsInvalid() {
        givenBulkClaimAndLock(bulkSlotSession(false, false));
        when(bulkReservationRequestRepository.releaseClaim(BULK_REQUEST_ID)).thenReturn(1);

        final BulkReservationOutcome outcome = reservationService.reserveBulk(
                bulkRequest(BULK_REQUEST_ID, "2026-12-23T10:00:00.000Z", null, 3));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.INVALID));
        assertThat(outcome.detail(), containsString("is not on the date of session"));
        verify(bulkReservationRequestRepository).releaseClaim(BULK_REQUEST_ID);
        verifyNothingBulkWritten();
    }

    @Test
    void bulkComparesTheStartTimesUtcDateWithTheSessionDate() {
        // 00:30 on the 23rd at +01:00 is 23:30 on the 22nd in UTC: the session's date.
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSlotSession(false, false);
        givenBulkClaimAndLock(session);
        when(sessionsService.bookableCount(session, null)).thenReturn(5);
        givenBulkWritesSucceed();

        final BulkReservationOutcome outcome = reservationService.reserveBulk(
                bulkRequest(BULK_REQUEST_ID, "2026-12-23T00:30:00+01:00", null, 1));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.GRANTED));
    }

    @Test
    @SuppressWarnings(UNCHECKED)
    void bulkLogsOneReservedEventPerHoldAndRecordsTheIdsInGrantOrder() {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSlotSession(false, false);
        givenBulkClaimAndLock(session);
        when(sessionsService.bookableCount(session, null)).thenReturn(10);
        givenBulkWritesSucceed();

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(null, 3));

        final ArgumentCaptor<Collection<AllocatedListing>> logged = ArgumentCaptor.forClass(Collection.class);
        verify(bookingLogRepository, times(1)).record(eq(BookingState.RESERVED), logged.capture());
        assertThat(logged.getValue().stream().map(AllocatedListing::getBookingId).toList(), is(outcome.bookingIds()));
        verify(bulkReservationRequestRepository).recordGrant(BULK_REQUEST_ID, String.join(",", outcome.bookingIds()));
        final InOrder order = inOrder(bulkReservationRequestRepository, courtScheduleRepository, bookingLogRepository);
        order.verify(bulkReservationRequestRepository).claim(anyString(), anyString(), anyString());
        order.verify(courtScheduleRepository).acquireHoldLock(CourtScheduleRepository.holdLockKey(BULK_SESSION_ID));
        order.verify(courtScheduleRepository).findById(BULK_SESSION_ID);
        order.verify(courtScheduleRepository).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
        order.verify(bookingLogRepository).record(eq(BookingState.RESERVED), anyCollection());
        order.verify(bulkReservationRequestRepository).recordGrant(anyString(), anyString());
    }

    @Test
    void bulkFailsWhenTheWriteReportsFailure() {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSlotSession(false, false);
        givenBulkClaimAndLock(session);
        when(sessionsService.bookableCount(session, null)).thenReturn(10);
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().success(false).msg("failed"));
        when(allocatedListingRepository.findUnconfirmedByBookingIds(anyCollection())).thenAnswer(this::rowsFor);

        assertThrows(IllegalStateException.class, () -> reservationService.reserveBulk(bulkRequest(null, 3)));

        verify(bookingLogRepository, never()).record(any(), anyCollection());
        verify(bulkReservationRequestRepository, never()).recordGrant(anyString(), anyString());
    }

    @Test
    void bulkFailsWhenFewerHoldsComeBackThanWereWritten() {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSlotSession(false, false);
        givenBulkClaimAndLock(session);
        when(sessionsService.bookableCount(session, null)).thenReturn(10);
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg(SUCCESS).success(true));
        when(allocatedListingRepository.findUnconfirmedByBookingIds(anyCollection())).thenReturn(List.of(hold(BULK_SESSION_ID)));

        assertThrows(IllegalStateException.class, () -> reservationService.reserveBulk(bulkRequest(null, 3)));

        verify(bulkReservationRequestRepository, never()).recordGrant(anyString(), anyString());
    }

    @Test
    void bulkFingerprintTreatsTheSameInstantAndAnAbsentDurationAsTheSameBody() {
        final String full = ReservationService.fingerprintOf(bulkRequest(BULK_REQUEST_ID, "2026-12-22T10:00:00.000Z", null, 3));
        final String shortForm = ReservationService.fingerprintOf(bulkRequest(BULK_REQUEST_ID, "2026-12-22T10:00Z", null, 3));
        final CourtschedulerCreateUnconfirmedBookingsBulk explicitNull = bulkRequest(BULK_REQUEST_ID, BULK_START, null, 3);
        explicitNull.setDuration(null);

        assertThat(shortForm, is(full));
        assertThat(ReservationService.fingerprintOf(explicitNull), is(full));
        assertThat(ReservationService.fingerprintOf(bulkRequest(BULK_REQUEST_ID, BULK_START, 0, 3)), not(full));
        assertThat(ReservationService.fingerprintOf(bulkRequest(BULK_REQUEST_ID, BULK_START, 20, 3)),
                not(ReservationService.fingerprintOf(bulkRequest(BULK_REQUEST_ID, BULK_START, 30, 3))));
        assertThat(ReservationService.fingerprintOf(bulkRequest(BULK_REQUEST_ID, BULK_START, null, 4)), not(full));
        assertThat(ReservationService.fingerprintOf(bulkRequest(BULK_REQUEST_ID, "2026-12-22T11:00:00.000Z", null, 3)), not(full));
    }

    @Test
    void bulkOnADurationBasedSplitSessionIsNotSupported() {
        givenBulkClaimAndLock(bulkDurationSession(MAGISTRATES, true, false));
        when(bulkReservationRequestRepository.releaseClaim(BULK_REQUEST_ID)).thenReturn(1);

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(60, 3));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.SESSION_NOT_SUPPORTED));
        verify(bulkReservationRequestRepository).releaseClaim(BULK_REQUEST_ID);
        verify(sessionsService, never()).bookableCount(any(), any());
        verifyNothingBulkWritten();
    }

    @Test
    void bulkOnAnOverbookableDurationBasedSplitSessionIsNotSupportedEither() {
        givenBulkClaimAndLock(bulkDurationSession(MAGISTRATES, true, true));
        when(bulkReservationRequestRepository.releaseClaim(BULK_REQUEST_ID)).thenReturn(1);

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(60, 3));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.SESSION_NOT_SUPPORTED));
        verify(sessionsService, never()).bookableCount(any(), any());
        verifyNothingBulkWritten();
    }

    @Test
    void bulkOnASlotBasedSessionIgnoresTheSplitFlag() {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSlotSession(false, true);
        givenBulkClaimAndLock(session);
        when(sessionsService.bookableCount(session, null)).thenReturn(5);
        givenBulkWritesSucceed();

        final BulkReservationOutcome outcome = reservationService.reserveBulk(bulkRequest(null, 2));

        assertThat(outcome.status(), is(BulkReservationOutcome.Status.GRANTED));
        assertThat(outcome.bookingIds(), hasSize(2));
    }

    @Test
    void bulkFailsWhenRecordingTheGrantUpdatesNoRow() {
        assertBulkFailsWhenRecordGrantUpdates(0);
    }

    @Test
    void bulkFailsWhenRecordingTheGrantUpdatesMoreThanOneRow() {
        assertBulkFailsWhenRecordGrantUpdates(2);
    }

    @Test
    void bulkRefusalFailsInsteadWhenTheClaimCannotBeReleased() {
        when(bulkReservationRequestRepository.claim(eq(BULK_REQUEST_ID), eq(BULK_SESSION_ID), anyString())).thenReturn(1);
        when(courtScheduleRepository.findById(BULK_SESSION_ID)).thenReturn(Optional.empty());
        when(bulkReservationRequestRepository.releaseClaim(BULK_REQUEST_ID)).thenReturn(0);

        assertThrows(IllegalStateException.class, () -> reservationService.reserveBulk(bulkRequest(null, 3)));
    }

    private void assertBulkFailsWhenRecordGrantUpdates(final int rows) {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSlotSession(false, false);
        givenBulkClaimAndLock(session);
        when(sessionsService.bookableCount(session, null)).thenReturn(10);
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg(SUCCESS).success(true));
        when(allocatedListingRepository.findUnconfirmedByBookingIds(anyCollection())).thenAnswer(this::rowsFor);
        when(bulkReservationRequestRepository.recordGrant(eq(BULK_REQUEST_ID), anyString())).thenReturn(rows);

        assertThrows(IllegalStateException.class, () -> reservationService.reserveBulk(bulkRequest(null, 3)));
    }

    private void givenBulkClaimAndLock(final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session) {
        when(bulkReservationRequestRepository.claim(eq(BULK_REQUEST_ID), eq(BULK_SESSION_ID), anyString())).thenReturn(1);
        when(courtScheduleRepository.findById(BULK_SESSION_ID)).thenReturn(Optional.of(session));
    }

    private void givenBulkWritesSucceed() {
        when(courtScheduleRepository.saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(new Result().msg(SUCCESS).success(true));
        when(allocatedListingRepository.findUnconfirmedByBookingIds(anyCollection())).thenAnswer(this::rowsFor);
        when(bulkReservationRequestRepository.recordGrant(eq(BULK_REQUEST_ID), anyString())).thenReturn(1);
    }

    /** One unconfirmed row per booking id asked for, in the order asked. */
    private List<AllocatedListing> rowsFor(final org.mockito.invocation.InvocationOnMock invocation) {
        final Collection<String> ids = invocation.getArgument(0);
        return ids.stream().map(id -> {
            final AllocatedListing row = hold(BULK_SESSION_ID);
            row.setBookingId(id);
            row.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
            return row;
        }).toList();
    }

    @SuppressWarnings(UNCHECKED)
    private List<AllocatedSlot> capturedBulkHolds() {
        final ArgumentCaptor<List<AllocatedSlot>> slots = ArgumentCaptor.forClass(List.class);
        verify(courtScheduleRepository).saveBookedSlots(slots.capture(), anyBoolean(), anyBoolean(), anyBoolean());
        return slots.getValue();
    }

    private void verifyNothingBulkWritten() {
        verify(courtScheduleRepository, never()).saveBookedSlots(anyList(), anyBoolean(), anyBoolean(), anyBoolean());
        verify(bookingLogRepository, never()).record(any(), anyCollection());
        verify(bulkReservationRequestRepository, never()).recordGrant(anyString(), anyString());
    }

    private static CourtschedulerCreateUnconfirmedBookingsBulk bulkRequest(final Integer duration, final int numberOfSlots) {
        return bulkRequest(BULK_REQUEST_ID, BULK_START, duration, numberOfSlots);
    }

    private static CourtschedulerCreateUnconfirmedBookingsBulk bulkRequest(final String requestId, final String start,
                                                                           final Integer duration, final int numberOfSlots) {
        return new CourtschedulerCreateUnconfirmedBookingsBulk()
                .requestId(requestId)
                .courtScheduleId(BULK_SESSION_ID)
                .hearingStartTime(start)
                .duration(duration)
                .numberOfSlots(numberOfSlots);
    }

    private static BulkReservationRequest storedBulk(final String fingerprint, final String bookingIds) {
        final BulkReservationRequest stored = new BulkReservationRequest();
        stored.setRequestId(BULK_REQUEST_ID);
        stored.setCourtScheduleId(BULK_SESSION_ID);
        stored.setRequestFingerprint(fingerprint);
        stored.setBookingIds(bookingIds);
        return stored;
    }

    private static uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule bulkSlotSession(final boolean overbookable,
                                                                                              final boolean adSplit) {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSession(overbookable, adSplit);
        session.setSlotBased(true);
        session.setMaxSlots(60);
        session.setJurisdiction(MAGISTRATES);
        return session;
    }

    private static uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule bulkDurationSession(final String jurisdiction,
                                                                                                  final boolean adSplit,
                                                                                                  final boolean overbookable) {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = bulkSession(overbookable, adSplit);
        session.setSlotBased(false);
        session.setMaxDuration(360);
        session.setJurisdiction(jurisdiction);
        return session;
    }

    private static uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule bulkSession(final boolean overbookable,
                                                                                          final boolean adSplit) {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session =
                new uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule();
        session.setCourtScheduleId(BULK_SESSION_ID);
        session.setActive(true);
        session.setOuCode(BULK_OU_CODE);
        session.setSessionDate(BULK_SESSION_DATE);
        session.setIsOverbookingAllowed(overbookable);
        session.setSupportAdSplit(adSplit);
        return session;
    }
}
