package uk.gov.moj.cpp.courtscheduler.api.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static uk.gov.moj.cpp.platform.test.data.utils.FileUtil.fileToString;
import static org.springframework.test.util.ReflectionTestUtils.setField;

import uk.gov.moj.cpp.courtscheduler.api.converter.AllocatedSlotConverter;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedSlot;
import uk.gov.moj.cpp.courtscheduler.openapi.model.ChangeCourtRoomForMultidayHearingRequest;
import uk.gov.moj.cpp.courtscheduler.domain.ChangeCourtRoomForMultidayHearingResponse;
import uk.gov.moj.cpp.courtscheduler.common.service.ReferenceDataCache;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtRoom;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CrownFallbackRequest;
import uk.gov.moj.cpp.courtscheduler.domain.CrownFallbackResponse;
import uk.gov.moj.cpp.courtscheduler.domain.CrownFallbackSearchResult;
import uk.gov.moj.cpp.courtscheduler.domain.CrownFallbackSessionDetails;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CrownSearchAndBookRequest;
import uk.gov.moj.cpp.courtscheduler.domain.CrownSearchAndBookResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Hearing;
import uk.gov.moj.cpp.courtscheduler.openapi.model.ListHearingSlotsResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.MagsSearchAndBookRequest;
import uk.gov.moj.cpp.courtscheduler.domain.MagsSearchAndBookResponse;
import uk.gov.moj.cpp.courtscheduler.domain.BookedPastSession;
import uk.gov.moj.cpp.courtscheduler.openapi.model.ProvisionalBookingInfo;
import uk.gov.moj.cpp.courtscheduler.openapi.model.RequestedDay;
import uk.gov.moj.cpp.courtscheduler.openapi.model.RequestedSlots;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Result;
import uk.gov.moj.cpp.courtscheduler.exception.CrownFallbackInvalidRequestException;
import uk.gov.moj.cpp.courtscheduler.exception.CrownFallbackNoSessionException;
import uk.gov.moj.cpp.courtscheduler.exception.ExtendMultidayHearingException;
import uk.gov.moj.cpp.courtscheduler.exception.MoveHearingToPastDateNoSessionException;
import uk.gov.moj.cpp.courtscheduler.exception.NoAllocationOnDateException;
import uk.gov.moj.cpp.courtscheduler.exception.NoSessionAvailableException;
import uk.gov.moj.cpp.courtscheduler.persist.entity.AllocatedListing;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;
import uk.gov.moj.cpp.courtscheduler.repository.ProvisionalBookingRepository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SlotsUpdateServiceTest {
    private static final String DATE_2026_04_21 = "2026-04-21";
    private static final String VALUE_731816 = "731816";
    private static final String CROWN_2 = "CROWN";
    private static final String CROWN_FB_LIST_2 = "CROWN_FB_LIST";
    private static final String MOVE_2 = "MOVE";
    private static final String CS_EXISTING_DAY2 = "cs-existing-day2";
    private static final String CS_OLD_DAY1 = "cs-old-day1";
    private static final String CS_OLD_DAY2 = "cs-old-day2";
    private static final String CS_OLD_DAY3 = "cs-old-day3";
    private static final String CS_OWN_DAY1 = "cs-own-day1";
    private static final String CS1 = "cs1";
    private static final String CS2 = "cs2";
    private static final String CS2B = "cs2b";
    private static final String CS3 = "cs3";
    private static final String CS3B = "cs3b";
    private static final String TEST_HEARING = "test-hearing";
    private static final String UNCHECKED = "unchecked";
    private static final String MOVE_TO_PAST_DATE_SOURCE = "MOVE_TO_PAST_DATE";
    private static final String CROWN_FB_UPDATE_2 = "CROWN_FB_UPDATE";
    private static final String CS_HELD = "cs-held";
    private static final String CS_HELD_2 = "cs-held-2";
    private static final String CS_TARGET = "cs-target";
    private static final String ROOM_A = "11111111-1111-1111-1111-111111111111";
    private static final String DATE_2026_09_01 = "2026-09-01";
    private static final String SOURCE_AUTO_CREATE_SAB = "AUTO_CREATE_SAB";
    private static final String SOURCE_EXEMPT_SAB = "EXEMPT_SAB";
    private static final String SOURCE_NONPOLICE = "NONPOLICE";
    private static final String REF_ROOM_NAME = "Courtroom 04";
    private static final int REF_ROOM_NUMBER = 2381;
    private static final String REF_OU_CODE = "C01SW00";
    private static final String REF_COURT_HOUSE_NAME = "Southwark Crown Court";
    private static final String REF_OPERATIONAL_UNIT = "C01";


    @Mock
    private CourtScheduleRepository courtScheduleRepository;

    @Mock
    private ProvisionalBookingRepository provisionalBookingRepository;

    @Mock
    private uk.gov.moj.cpp.courtscheduler.repository.AllocatedListingRepository allocatedListingRepository;

    @Mock
    private Logger logger;

    @Mock
    private uk.gov.moj.cpp.courtscheduler.common.service.ExtendMultidayHearingService extendMultidayHearingService;

    @Mock
    private ReferenceDataCache referenceDataCache;

    @InjectMocks
    private SlotsUpdateService service;

    @BeforeEach
    void setup() {
        setField(service, "courtScheduleRepository", courtScheduleRepository);
        setField(service, "provisionalBookingRepository", provisionalBookingRepository);
        setField(service, "allocatedListingRepository", allocatedListingRepository);
        setField(service, "extendMultidayHearingService", extendMultidayHearingService);
        setField(service, "referenceDataCache", referenceDataCache);
    }

    @Test
    void shouldUpdateAllocatedSlots() {

        final String payload = fileToString("/test-data/courtscheduler.update.available.hearing.slots.json");
        final List<AllocatedSlot> allocatedSlots = new AllocatedSlotConverter().convert(payload).getHearingSlots();
        when(courtScheduleRepository.saveBookedSlots(any(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg("").success(true));
        service.update(allocatedSlots);

        verify(courtScheduleRepository).saveBookedSlots(allocatedSlots, false, false);
    }

    @Test
    void shouldUpdateAllocatedSlotsWithBookingId() throws JsonProcessingException {

        final String payload = fileToString("/test-data/courtscheduler.update.available.hearing.slots-with-bookingid.json");
        final List<AllocatedSlot> allocatedSlots = new AllocatedSlotConverter().convert(payload).getHearingSlots();

        final String provisionalBookingPayload = fileToString("/test-data/courtscheduler.get.provisional.hearing.slots.json");
        final List<ProvisionalBookingInfo> provisionalBookingInfos = new ObjectMapper().findAndRegisterModules().readValue(provisionalBookingPayload, new TypeReference<List<ProvisionalBookingInfo>>() {
        });

        final Map<String, Instant> courtScheduleInfo = provisionalBookingInfos
                .stream()
                .collect(Collectors.toMap(ProvisionalBookingInfo::getCourtScheduleId, info -> info.getHearingStartTime().toInstant()));

        when(provisionalBookingRepository.getCourtScheduleInfo(any())).thenReturn(courtScheduleInfo);
        when(courtScheduleRepository.saveBookedSlots(any(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg("").success(true));
        service.update(allocatedSlots);

        verify(courtScheduleRepository, atLeastOnce()).saveBookedSlots(any(), eq(true), eq(false));
    }

    @Test
    void shouldThrowProvisionalSlotNotFoundExceptionWhenUpdateAllocatedSlotsWithBookingId() {

        Assertions.assertThrows(uk.gov.moj.cpp.courtscheduler.exception.ProvisionalSlotNotFoundException.class, () -> {
            final String payload = fileToString("/test-data/courtscheduler.update.available.hearing.slots-with-bookingid.json");
            final List<AllocatedSlot> allocatedSlots = new AllocatedSlotConverter().convert(payload).getHearingSlots();

            when(provisionalBookingRepository.getCourtScheduleInfo(any())).thenReturn(Collections.emptyMap());

            service.update(allocatedSlots);
        });
    }

    // -----------------------------------------------------------------------
    // CRITICAL 2: a booking's sessions resolve from reservations first, legacy
    // provisional_booking second; only "neither" is a not-found.
    // -----------------------------------------------------------------------

    @Test
    void shouldConfirmAReservationBackedBookingWithoutAnyLegacyProvisionalBookingRow() throws Exception {
        // Since Task 5 nothing writes provisional_booking, so reading only that table made every
        // new booking throw ProvisionalSlotNotFoundException and never reach the
        // isProvisionalSlot=true call that releases the reservation.
        final List<AllocatedSlot> allocatedSlots = bookingBasedSlots();
        final String bookingId = allocatedSlots.get(0).getBookingId();
        final String courtScheduleId = allocatedSlots.get(0).getCourtScheduleId();

        final AllocatedListing reservation = new AllocatedListing();
        reservation.setBookingId(bookingId);
        reservation.setCourtScheduleId(courtScheduleId);
        reservation.setHearingStartTime(Instant.ofEpochMilli(1_600_000_000_000L));
        reservation.setExpiresAt(LocalDate.now());

        when(allocatedListingRepository.findByBookingId(bookingId)).thenReturn(List.of(reservation));
        when(courtScheduleRepository.saveBookedSlots(any(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg("").success(true));

        service.update(allocatedSlots);

        // isProvisionalSlot=true is the only flag that reaches persistHearingSlots' release of the
        // bookingId-keyed hold, so the confirm path must still take it for a reservation.
        verify(courtScheduleRepository).saveBookedSlots(allocatedSlots, true, false);
        // and the legacy table must not be consulted when a reservation answered the question
        verify(provisionalBookingRepository, never()).getCourtScheduleInfo(any());
    }

    @Test
    void shouldFallBackToLegacyProvisionalBookingWhenTheBookingHasNoReservation() throws Exception {
        // Pre-go-live magistrates drafts have only a provisional_booking row and no TTL, so this
        // fallback has to keep working indefinitely.
        final List<AllocatedSlot> allocatedSlots = bookingBasedSlots();
        final String bookingId = allocatedSlots.get(0).getBookingId();
        final String courtScheduleId = allocatedSlots.get(0).getCourtScheduleId();

        when(allocatedListingRepository.findByBookingId(bookingId)).thenReturn(Collections.emptyList());
        when(provisionalBookingRepository.getCourtScheduleInfo(List.of(bookingId)))
                .thenReturn(Map.of(courtScheduleId, Instant.ofEpochMilli(1_600_000_000_000L)));
        when(courtScheduleRepository.saveBookedSlots(any(), anyBoolean(), anyBoolean())).thenReturn(new Result().msg("").success(true));

        service.update(allocatedSlots);

        verify(courtScheduleRepository).saveBookedSlots(allocatedSlots, true, false);
    }

    @Test
    void shouldIgnoreAConfirmedAllocationWhenResolvingABookingsSessions() throws Exception {
        // expires_at, not source, is the discriminator: a row with a null expiry under the same
        // key is a confirmed booking, not a hold, and must not answer for the booking.
        final List<AllocatedSlot> allocatedSlots = bookingBasedSlots();
        final String bookingId = allocatedSlots.get(0).getBookingId();

        final AllocatedListing confirmed = new AllocatedListing();
        confirmed.setBookingId(bookingId);
        confirmed.setHearingId("a-real-hearing-id");
        confirmed.setCourtScheduleId(allocatedSlots.get(0).getCourtScheduleId());
        confirmed.setExpiresAt(null);

        when(allocatedListingRepository.findByBookingId(bookingId)).thenReturn(List.of(confirmed));
        when(provisionalBookingRepository.getCourtScheduleInfo(List.of(bookingId))).thenReturn(Collections.emptyMap());

        Assertions.assertThrows(uk.gov.moj.cpp.courtscheduler.exception.ProvisionalSlotNotFoundException.class,
                () -> service.update(allocatedSlots));
    }

    @Test
    void shouldThrowProvisionalSlotNotFoundOnlyWhenBothSourcesAreEmpty() throws Exception {
        final List<AllocatedSlot> allocatedSlots = bookingBasedSlots();
        final String bookingId = allocatedSlots.get(0).getBookingId();

        when(allocatedListingRepository.findByBookingId(bookingId)).thenReturn(Collections.emptyList());
        when(provisionalBookingRepository.getCourtScheduleInfo(List.of(bookingId))).thenReturn(Collections.emptyMap());

        Assertions.assertThrows(uk.gov.moj.cpp.courtscheduler.exception.ProvisionalSlotNotFoundException.class,
                () -> service.update(allocatedSlots));

        verify(courtScheduleRepository, never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
    }

    private static List<AllocatedSlot> bookingBasedSlots() {
        final String payload = fileToString("/test-data/courtscheduler.update.available.hearing.slots-with-bookingid.json");
        return new AllocatedSlotConverter().convert(payload).getHearingSlots();
    }

    @Test
    void shouldThrowCourtScheduleIdNotMatchingExceptionWhenUpdateAllocatedSlotsWithBookingId() {

        Assertions.assertThrows(uk.gov.moj.cpp.courtscheduler.exception.CourtScheduleIdNotMatchingException.class, () -> {
            final String payload = fileToString("/test-data/courtscheduler.update.available.hearing.slots-with-bookingid-wrong-csId.json");
            final List<AllocatedSlot> allocatedSlots = new AllocatedSlotConverter().convert(payload).getHearingSlots();

            final String provisionalBookingPayload = fileToString("/test-data/courtscheduler.get.provisional.hearing.slots.json");
            final List<ProvisionalBookingInfo> provisionalBookingInfos = new ObjectMapper().findAndRegisterModules().readValue(provisionalBookingPayload, new TypeReference<List<ProvisionalBookingInfo>>() {
            });

            final Map<String, Instant> courtScheduleInfo = provisionalBookingInfos
                    .stream()
                    .collect(Collectors.toMap(ProvisionalBookingInfo::getCourtScheduleId, info -> info.getHearingStartTime().toInstant()));


            when(provisionalBookingRepository.getCourtScheduleInfo(any())).thenReturn(courtScheduleInfo);

            service.update(allocatedSlots);
        });
    }

    @Test
    void shouldListHearingSlotsAndReturnResponse() {
        final RequestedSlots wrapper = new RequestedSlots();

        final Hearing hearing1 = new Hearing();
        final String hearingId1 = UUID.randomUUID().toString();
        hearing1.setHearingId(hearingId1);
        final Hearing hearing2 = new Hearing();
        final String hearingId2 = UUID.randomUUID().toString();
        hearing2.setHearingId(hearingId2);
        final List<Hearing> hearings = List.of(hearing1, hearing2);

        when(courtScheduleRepository.updateListHearingSlots(wrapper)).thenReturn(hearings);

        final ListHearingSlotsResponse response = service.listHearingSlots(wrapper);

        assertNotNull(response);
        assertEquals(2, response.getHearings().size());
        assertEquals(hearingId1, response.getHearings().get(0).getHearingId());
        verify(courtScheduleRepository).updateListHearingSlots(wrapper);
        verifyNoMoreInteractions(courtScheduleRepository);
    }

    private static CourtRoom referenceDataCourtRoom(final String courtRoomId) {
        return new CourtRoom()
                .id(courtRoomId)
                .courtroomName(REF_ROOM_NAME)
                .cppCourtRoomId(REF_ROOM_NUMBER)
                .oucode(REF_OU_CODE)
                .oucodeL3Name(REF_COURT_HOUSE_NAME)
                .oucodeL2Code(REF_OPERATIONAL_UNIT);
    }

    /* default */
    @Nested
    class AreConsecutiveBusinessDays {

        @Test
        void shouldReturnTrueForConsecutiveWeekdays() {
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = buildConsecutiveSessions(
                    LocalDate.of(2026, 3, 2), 3); // Mon, Tue, Wed
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnTrueForFridayToMonday() {
            // Fri→Mon: consecutive business days (weekend skipped)
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 6)),  // Friday
                    buildSession(LocalDate.of(2026, 3, 9))); // Monday
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnFalseForFridayToTuesday() {
            // Fri→Tue: NOT consecutive business days (Monday is missing)
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 6)),   // Friday
                    buildSession(LocalDate.of(2026, 3, 10))); // Tuesday
            Assertions.assertFalse(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnTrueForThursdayToFriday() {
            // Thu→Fri is consecutive
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 5)),  // Thursday
                    buildSession(LocalDate.of(2026, 3, 6))); // Friday
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnFalseForGapInWeekdays() {
            // Mon→Wed: Tuesday is missing
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 2)),  // Monday
                    buildSession(LocalDate.of(2026, 3, 4))); // Wednesday
            Assertions.assertFalse(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnTrueForSingleSession() {
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 2)));
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnTrueForThursdayFridayMonday() {
            // Thu→Fri→Mon: consecutive business days spanning a weekend
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 5)),  // Thursday
                    buildSession(LocalDate.of(2026, 3, 6)),  // Friday
                    buildSession(LocalDate.of(2026, 3, 9))); // Monday
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnFalseForThursdayFridayTuesday() {
            // Thu→Fri→Tue: Monday is missing after the weekend
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 5)),   // Thursday
                    buildSession(LocalDate.of(2026, 3, 6)),   // Friday
                    buildSession(LocalDate.of(2026, 3, 10))); // Tuesday
            Assertions.assertFalse(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnTrueForFullWeekWithWeekendInMiddle() {
            // Wed→Thu→Fri→Mon→Tue: 5 consecutive business days spanning one weekend
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 4)),   // Wednesday
                    buildSession(LocalDate.of(2026, 3, 5)),   // Thursday
                    buildSession(LocalDate.of(2026, 3, 6)),   // Friday
                    buildSession(LocalDate.of(2026, 3, 9)),   // Monday
                    buildSession(LocalDate.of(2026, 3, 10))); // Tuesday
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnFalseForFiveDaysWithMissingMondayAfterWeekend() {
            // Wed→Thu→Fri→Tue→Wed: Monday missing after weekend breaks the chain
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 4)),   // Wednesday
                    buildSession(LocalDate.of(2026, 3, 5)),   // Thursday
                    buildSession(LocalDate.of(2026, 3, 6)),   // Friday
                    buildSession(LocalDate.of(2026, 3, 10)),  // Tuesday (Monday missing!)
                    buildSession(LocalDate.of(2026, 3, 11))); // Wednesday
            Assertions.assertFalse(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnTrueForFridayThroughNextThursday() {
            // Fri→Mon→Tue→Wed→Thu: 5 business days starting Friday
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 6)),   // Friday
                    buildSession(LocalDate.of(2026, 3, 9)),   // Monday
                    buildSession(LocalDate.of(2026, 3, 10)),  // Tuesday
                    buildSession(LocalDate.of(2026, 3, 11)),  // Wednesday
                    buildSession(LocalDate.of(2026, 3, 12))); // Thursday
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnTrueAcrossUkDstSpringForwardBoundary() {
            // BST starts on Sun 2026-03-29. Fri→Mon must remain "consecutive business days" across the clock change.
            // LocalDate arithmetic is zone-agnostic, so DST must not affect the predicate.
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 3, 27)),  // Friday (GMT)
                    buildSession(LocalDate.of(2026, 3, 30))); // Monday (BST)
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnTrueAcrossUkDstFallBackBoundary() {
            // GMT resumes on Sun 2026-10-25. Fri→Mon across the fall-back must remain consecutive.
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2026, 10, 23)),  // Friday (BST)
                    buildSession(LocalDate.of(2026, 10, 26))); // Monday (GMT)
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnTrueAcrossLeapDayWeekdayTransition() {
            // 2024 is a leap year. Feb 28 (Wed) → Feb 29 (Thu) → Mar 1 (Fri) are consecutive weekdays.
            // Locks in that plusDays(1) handles leap years correctly for the business-day predicate.
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2024, 2, 28)),  // Wednesday
                    buildSession(LocalDate.of(2024, 2, 29)),  // Thursday (leap day)
                    buildSession(LocalDate.of(2024, 3, 1)));  // Friday
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }

        @Test
        void shouldReturnTrueAcrossYearBoundary() {
            // Fri 2024-12-27 → Mon 2024-12-30 → Tue 2024-12-31 → Wed 2025-01-01 → Thu 2025-01-02
            // Tests that the predicate works across a calendar-year flip.
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = List.of(
                    buildSession(LocalDate.of(2024, 12, 27)),  // Friday
                    buildSession(LocalDate.of(2024, 12, 30)),  // Monday
                    buildSession(LocalDate.of(2024, 12, 31)),  // Tuesday
                    buildSession(LocalDate.of(2025, 1, 1)),    // Wednesday
                    buildSession(LocalDate.of(2025, 1, 2)));   // Thursday
            assertTrue(SlotsUpdateService.areConsecutiveBusinessDays(sessions, TEST_HEARING));
        }
    }

    private static List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> buildConsecutiveSessions(
            final LocalDate startDate, final int count) {
        final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> sessions = new ArrayList<>();
        LocalDate date = startDate;
        for (int i = 0; i < count; i++) {
            sessions.add(buildSession(date));
            date = date.plusDays(1);
        }
        return sessions;
    }

    private static uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule buildSession(final LocalDate date) {
        return buildSession(date, 360, 0, false);
    }

    /** Like {@link #buildSession(LocalDate)}, but with an explicit courtScheduleId rather than a random UUID. */
    private static uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule buildSessionWithId(
            final LocalDate date, final String courtScheduleId) {
        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule cs = buildSession(date);
        cs.setCourtScheduleId(courtScheduleId);
        return cs;
    }

    /** Like {@link #buildSession(LocalDate, int, int, boolean)}, but with an explicit courtScheduleId. */
    private static uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule buildSessionOn(
            final LocalDate date, final int maxDuration, final int totalBooked,
            final boolean overbookingAllowed, final String courtScheduleId) {
        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule cs =
                buildSession(date, maxDuration, totalBooked, overbookingAllowed);
        cs.setCourtScheduleId(courtScheduleId);
        return cs;
    }

    private static uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule buildSession(
            final LocalDate date, final int maxDuration, final int totalBooked, final boolean overbookingAllowed) {
        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule cs = new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule();
        cs.setCourtScheduleId(UUID.randomUUID().toString());
        cs.setSessionDate(date);
        cs.setOuCode("OU123");
        cs.setCourtRoomId(UUID.randomUUID().toString());
        cs.setCourtRoomName("Court Room 1");
        cs.setBusinessType("TRFL");
        cs.setMaxDuration(maxDuration);
        cs.setTotalBooked(totalBooked);
        cs.setAvailableDuration(maxDuration - totalBooked);
        cs.setOverbookingAllowed(overbookingAllowed);
        return cs;
    }

    /* default */
    @Nested
    class GetEffectiveAvailableDuration {

        @Test
        void shouldCalculateForRegularSession() {
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule cs =
                    buildSession(LocalDate.of(2026, 3, 2), 360, 50, false);
            assertEquals(310, SlotsUpdateService.getEffectiveAvailableDuration(cs));
        }

        @Test
        void shouldCalculateForAllDaySplitSession() {
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule cs = new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule();
            cs.setAllDaySplit(true);
            cs.setMaxDurationForMorning(200);
            cs.setMaxDurationForAfternoon(200);
            cs.setTotalBookedForMorning(20);
            cs.setTotalBookedForAfternoon(30);
            assertEquals(350, SlotsUpdateService.getEffectiveAvailableDuration(cs));
        }
    }

    // ─── F1: bookable-preferring per-date dedupe (court-calendar always-assign rule) ──────────

    /* default */
    @Nested
    class DedupeByDatePreferringBookable {

        private static final int REQUIRED = 360;

        @Test
        void shouldPreferRowWithCapacityOverFullRowRegardlessOfOrder() {
            final LocalDate date = LocalDate.of(2026, 3, 2);
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule full = buildSession(date, 360, 360, false);
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule free = buildSession(date, 360, 0, false);

            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> fullFirst =
                    SlotsUpdateService.dedupeByDatePreferringBookable(List.of(full, free), REQUIRED);
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> freeFirst =
                    SlotsUpdateService.dedupeByDatePreferringBookable(List.of(free, full), REQUIRED);

            assertEquals(1, fullFirst.size());
            assertEquals(free.getCourtScheduleId(), fullFirst.get(0).getCourtScheduleId());
            assertEquals(free.getCourtScheduleId(), freeFirst.get(0).getCourtScheduleId());
        }

        @Test
        void shouldPreferNonOverbookableWhenBothFit() {
            // Parity with slot-search's preferNonOverbooking: when both rows can take the booking,
            // the strictly-managed session wins so search advertising and booking agree.
            final LocalDate date = LocalDate.of(2026, 3, 2);
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule overbookable = buildSession(date, 360, 0, true);
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule strict = buildSession(date, 360, 0, false);

            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> result =
                    SlotsUpdateService.dedupeByDatePreferringBookable(List.of(overbookable, strict), REQUIRED);

            assertEquals(strict.getCourtScheduleId(), result.get(0).getCourtScheduleId());
        }

        @Test
        void shouldPreferOverbookableWhenNeitherFits() {
            // The RC-3 defect inverted: when every row on the date is full, the explicitly
            // overbookable one must represent the date rather than the full strict sibling.
            final LocalDate date = LocalDate.of(2026, 3, 2);
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule fullStrict = buildSession(date, 360, 360, false);
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule fullOverbookable = buildSession(date, 360, 360, true);

            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> result =
                    SlotsUpdateService.dedupeByDatePreferringBookable(List.of(fullStrict, fullOverbookable), REQUIRED);

            assertEquals(fullOverbookable.getCourtScheduleId(), result.get(0).getCourtScheduleId());
        }

        @Test
        void shouldSortByDateAndSkipNullDates() {
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule later = buildSession(LocalDate.of(2026, 3, 3), 360, 0, false);
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule earlier = buildSession(LocalDate.of(2026, 3, 2), 360, 0, false);
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule dateless = buildSession(LocalDate.of(2026, 3, 4), 360, 0, false);
            dateless.setSessionDate(null);

            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> result =
                    SlotsUpdateService.dedupeByDatePreferringBookable(List.of(later, dateless, earlier), REQUIRED);

            assertEquals(2, result.size());
            assertEquals(earlier.getCourtScheduleId(), result.get(0).getCourtScheduleId());
            assertEquals(later.getCourtScheduleId(), result.get(1).getCourtScheduleId());
        }
    }

    /* default */
    @Nested
    class CrownFallbackSearchAndBook {

        @Test
        void shouldReturnExistingAllocationOnIdempotentReplay() {
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId);

            final AllocatedListing existing = new AllocatedListing();
            existing.setId(UUID.randomUUID().toString());
            existing.setHearingId(hearingId);
            existing.setCourtScheduleId(UUID.randomUUID().toString());
            existing.setCourtRoomId(731_816);
            existing.setDuration(10);
            existing.setRotaBusinessType("CR");
            existing.setSource(CROWN_FB_LIST_2);
            existing.setHearingStartTime(java.sql.Timestamp.valueOf("2026-04-21 09:00:00").toInstant());

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.of(existing));
            // SPRDT-1274: the replay resolves the room UUID from the allocated session — the
            // allocated_listings row only carries the legacy Integer room number.
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule allocatedSession =
                    new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule();
            allocatedSession.setCourtScheduleId(existing.getCourtScheduleId());
            allocatedSession.setCourtRoomId("731816c1-5ee4-373a-9bda-840e13a5bcb0");
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(existing.getCourtScheduleId())))
                    .thenReturn(List.of(allocatedSession));

            final CrownFallbackResponse response = service.crownFallbackSearchAndBook(request);

            assertEquals(hearingId, response.hearingId());
            assertEquals(existing.getCourtScheduleId(), response.courtScheduleId());
            assertEquals("731816c1-5ee4-373a-9bda-840e13a5bcb0", response.courtRoomId());
            assertEquals(10, response.durationInMinutes());
            assertEquals(CROWN_FB_LIST_2, response.source());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        @Test
        void shouldBookAndReturnSuccessWhenFallbackFindsNonDraftSession() {
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId);
            final String scheduleId = UUID.randomUUID().toString();

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());

            final CourtSchedule session = buildSession(scheduleId, LocalDate.parse(DATE_2026_04_21), false, "CR");
            when(courtScheduleRepository.searchCrownFallbackSlots(
                    eq(request.getCourtCentreId()), eq(request.getHearingDate()),
                    eq(10), eq(request.getCourtRoomId()), eq(request.getEarliestHearingTime())))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(session, false)));

            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownFallbackResponse response = service.crownFallbackSearchAndBook(request);

            assertEquals(scheduleId, response.courtScheduleId());
            assertEquals(false, response.isDraft());
            assertEquals(false, response.overbooked());
            assertEquals("CR", response.businessType());
            assertEquals(CROWN_FB_LIST_2, response.source());
        }

        @Test
        void shouldMarkResponseOverbookedWhenOverbookingFallbackUsed() {
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId);
            final String scheduleId = UUID.randomUUID().toString();

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());

            final CourtSchedule session = buildSession(scheduleId, LocalDate.parse(DATE_2026_04_21), false, "CR");
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(session, true)));

            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownFallbackResponse response = service.crownFallbackSearchAndBook(request);

            assertEquals(true, response.overbooked());
        }

        @Test
        void shouldAutoCreateSessionAndBookWhenSearchReturnsEmpty() {
            // SPRDT-1159: no bookable session on the requested date/room -> courtscheduler creates one
            // on the fly from the request parameters and the hearing books onto it in the same response.
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId);
            final String createdScheduleId = UUID.randomUUID().toString();

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.empty());

            when(referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(request.getCourtRoomId(), request.getCourtCentreId()))
                    .thenReturn(Optional.of(referenceDataCourtRoom(request.getCourtRoomId())));

            final CourtSchedule created = buildSession(createdScheduleId, request.getHearingDate(), false, "CR");
            final org.mockito.ArgumentCaptor<CrownFallbackSessionDetails> detailsCaptor =
                    org.mockito.ArgumentCaptor.forClass(CrownFallbackSessionDetails.class);
            when(courtScheduleRepository.createCrownFallbackSession(eq(request), detailsCaptor.capture()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(created, false)));
            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotCaptor =
                    org.mockito.ArgumentCaptor.captor();
            when(courtScheduleRepository.saveBookedSlots(slotCaptor.capture(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownFallbackResponse response = service.crownFallbackSearchAndBook(request);

            assertEquals(createdScheduleId, response.courtScheduleId());
            assertEquals(false, response.isDraft());
            assertEquals(false, response.overbooked());
            // SPRDT-1670: the room-dependent fields handed to the repository are the reference-data
            // courtroom's, for the centre the request names.
            assertEquals(new CrownFallbackSessionDetails(request.getCourtRoomId(), REF_ROOM_NAME, REF_ROOM_NUMBER,
                    REF_OU_CODE, REF_COURT_HOUSE_NAME, REF_OPERATIONAL_UNIT), detailsCaptor.getValue());
            // Allocation via on-the-fly session creation is stamped AUTO_CREATE_SAB on the DB row.
            assertEquals(SOURCE_AUTO_CREATE_SAB, slotCaptor.getValue().get(0).getSource());
            verify(allocatedListingRepository).updateSourceByHearingId(hearingId, SOURCE_AUTO_CREATE_SAB);
        }

        @Test
        void shouldThrowNoSessionExceptionWhenSearchEmptyAndAutoCreateHasNoTemplateSession() {
            // SPRDT-1283 / SPRDT-1670: creation is refused only when reference data gives no
            // courtroom, the centre has no session to copy metadata from AND the request carries no
            // ouCode. A named room always resolves or is refused, so this is a request without a room.
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId).courtRoomId(null);

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.empty());
            when(referenceDataCache.getFirstCpCourtRoomByCourtCentreId(request.getCourtCentreId())).thenReturn(Optional.empty());
            when(courtScheduleRepository.createCrownFallbackSession(request, CrownFallbackSessionDetails.unresolved()))
                    .thenReturn(Optional.empty());

            Assertions.assertThrows(CrownFallbackNoSessionException.class,
                    () -> service.crownFallbackSearchAndBook(request));
            verify(courtScheduleRepository, org.mockito.Mockito.never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        @Test
        void shouldRefuseWithCourtroomNotFoundAndCreateNothingWhenRequestedRoomIsNotInReferenceData() {
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId);

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.empty());
            when(referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(request.getCourtRoomId(), request.getCourtCentreId()))
                    .thenReturn(Optional.empty());

            final ExtendMultidayHearingException thrown = Assertions.assertThrows(
                    ExtendMultidayHearingException.class, () -> service.crownFallbackSearchAndBook(request));

            assertEquals(ExtendMultidayHearingException.ErrorCode.COURTROOM_NOT_FOUND, thrown.getErrorCode());
            verify(courtScheduleRepository, never()).createCrownFallbackSession(any(), any());
            verify(courtScheduleRepository, never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        @Test
        void shouldCreateDraftSessionInFirstCourtRoomOfCentreWhenNoRoomRequested() {
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId).courtRoomId(null);
            final String firstRoomId = UUID.randomUUID().toString();

            when(referenceDataCache.getFirstCpCourtRoomByCourtCentreId(request.getCourtCentreId()))
                    .thenReturn(Optional.of(referenceDataCourtRoom(firstRoomId)));

            final CrownFallbackSessionDetails details = detailsPassedToAutoCreate(hearingId, request);

            assertEquals(new CrownFallbackSessionDetails(firstRoomId, REF_ROOM_NAME, REF_ROOM_NUMBER,
                    REF_OU_CODE, REF_COURT_HOUSE_NAME, REF_OPERATIONAL_UNIT), details);
            verify(referenceDataCache, never()).getCpCourtRoomByCourtRoomIdAndCourtCentreId(any(), any());
        }

        @Test
        void shouldCreateDraftSessionWithoutReferenceDataWhenCentreHasNoCourtRoomInReferenceData() {
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId).courtRoomId(null);

            when(referenceDataCache.getFirstCpCourtRoomByCourtCentreId(request.getCourtCentreId())).thenReturn(Optional.empty());

            assertEquals(CrownFallbackSessionDetails.unresolved(), detailsPassedToAutoCreate(hearingId, request));
        }

        @Test
        void shouldCreateDraftSessionWithoutReferenceDataWhenReferenceDataCannotBeRead() {
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId).courtRoomId(null);

            when(referenceDataCache.getFirstCpCourtRoomByCourtCentreId(request.getCourtCentreId()))
                    .thenThrow(new org.springframework.web.client.ResourceAccessException("reference data is down"));

            assertEquals(CrownFallbackSessionDetails.unresolved(), detailsPassedToAutoCreate(hearingId, request));
        }

        /** Runs a fresh booking that has to create its session and returns the details the repository was given. */
        private CrownFallbackSessionDetails detailsPassedToAutoCreate(final String hearingId, final CrownFallbackRequest request) {
            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.empty());
            final org.mockito.ArgumentCaptor<CrownFallbackSessionDetails> detailsCaptor =
                    org.mockito.ArgumentCaptor.forClass(CrownFallbackSessionDetails.class);
            final CourtSchedule created = buildSession(UUID.randomUUID().toString(), request.getHearingDate(), true, "GENC");
            when(courtScheduleRepository.createCrownFallbackSession(eq(request), detailsCaptor.capture()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(created, false)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownFallbackResponse response = service.crownFallbackSearchAndBook(request);

            assertEquals(created.getCourtScheduleId(), response.courtScheduleId());
            return detailsCaptor.getValue();
        }

        @Test
        void shouldClampAllocatedListingStartTimeToSessionStartWhenRequestedTimeIsOutsideSessionWindow() {
            // SPRDT-1283 part 2: allocated_listings reflects the SESSION. A requested time outside
            // the booked session's window is clamped to the session start (the listing viewstore
            // keeps the user time — SPRDT-1274 — so the two stores deliberately diverge here).
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId)
                    .earliestHearingTime("2026-04-21T17:00:00Z");

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());
            final CourtSchedule session = buildSession(UUID.randomUUID().toString(), LocalDate.parse(DATE_2026_04_21), false, "CR");
            session.setSessionStartTime(Instant.parse("2026-04-21T10:00:00Z").atOffset(java.time.ZoneOffset.UTC));
            session.setSessionEndTime(Instant.parse("2026-04-21T16:00:00Z").atOffset(java.time.ZoneOffset.UTC));
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(session, false)));
            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotCaptor =
                    org.mockito.ArgumentCaptor.captor();
            when(courtScheduleRepository.saveBookedSlots(slotCaptor.capture(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            service.crownFallbackSearchAndBook(request);

            final String persistedStartTime = slotCaptor.getValue().get(0).getHearingStartTime();
            assertEquals(uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.toIsoString(
                            session.getSessionStartTime()),
                    persistedStartTime);
        }

        @Test
        void shouldKeepRequestedStartTimeOnAllocatedListingWhenInsideSessionWindow() {
            // Inside the session window the requested time is accurate w.r.t. the session and is
            // kept — the same rule getAdjustedHearingStartTime applies on the other booking paths.
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId)
                    .earliestHearingTime("2026-04-21T11:00:00Z");

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());
            final CourtSchedule session = buildSession(UUID.randomUUID().toString(), LocalDate.parse(DATE_2026_04_21), false, "CR");
            session.setSessionStartTime(Instant.parse("2026-04-21T10:00:00Z").atOffset(java.time.ZoneOffset.UTC));
            session.setSessionEndTime(Instant.parse("2026-04-21T16:00:00Z").atOffset(java.time.ZoneOffset.UTC));
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(session, false)));
            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotCaptor =
                    org.mockito.ArgumentCaptor.captor();
            when(courtScheduleRepository.saveBookedSlots(slotCaptor.capture(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            service.crownFallbackSearchAndBook(request);

            assertEquals("2026-04-21T11:00:00Z", slotCaptor.getValue().get(0).getHearingStartTime());
        }

        @Test
        void shouldThrowNoSessionExceptionWhenPersistFails() {
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId);

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());
            final CourtSchedule session = buildSession(UUID.randomUUID().toString(), LocalDate.parse(DATE_2026_04_21), false, "CR");
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(session, false)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("db failure").success(false));

            Assertions.assertThrows(CrownFallbackNoSessionException.class,
                    () -> service.crownFallbackSearchAndBook(request));
        }

        @Test
        void shouldThrowInvalidRequestWhenDurationExceedsSingleDayCap() {
            final CrownFallbackRequest request = validRequest(UUID.randomUUID().toString())
                    .durationInMinutes(400);

            Assertions.assertThrows(CrownFallbackInvalidRequestException.class,
                    () -> service.crownFallbackSearchAndBook(request));
        }

        @Test
        void shouldThrowInvalidRequestWhenDurationIsZero() {
            final CrownFallbackRequest request = validRequest(UUID.randomUUID().toString())
                    .durationInMinutes(0);

            Assertions.assertThrows(CrownFallbackInvalidRequestException.class,
                    () -> service.crownFallbackSearchAndBook(request));
        }

        @Test
        void shouldThrowInvalidRequestWhenRequiredFieldsMissing() {
            final CrownFallbackRequest request = new CrownFallbackRequest()
                    .hearingId(UUID.randomUUID().toString())
                    .durationInMinutes(10);
            // missing courtCentreId, hearingDate, source

            Assertions.assertThrows(CrownFallbackInvalidRequestException.class,
                    () -> service.crownFallbackSearchAndBook(request));
        }

        @Test
        void shouldStampExemptSabSourceOnAllocatedSlot() {
            // SPRDT-1159: allocated_listings.source records HOW the allocation was made — EXEMPT_SAB
            // for search-and-book onto an existing session. The caller's CROWN_FB_* label stays on
            // the response only (asserted elsewhere).
            final String hearingId = UUID.randomUUID().toString();
            final CrownFallbackRequest request = validRequest(hearingId).source("CROWN_FB_ADJOURN");

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());
            final CourtSchedule session = buildSession(UUID.randomUUID().toString(), LocalDate.parse(DATE_2026_04_21), false, "CR");
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(session, false)));

            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotCaptor =
                    org.mockito.ArgumentCaptor.captor();
            when(courtScheduleRepository.saveBookedSlots(slotCaptor.capture(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownFallbackResponse response = service.crownFallbackSearchAndBook(request);

            final List<AllocatedSlot> persisted = slotCaptor.getValue();
            assertEquals(1, persisted.size());
            assertEquals(SOURCE_EXEMPT_SAB, persisted.get(0).getSource());
            verify(allocatedListingRepository).updateSourceByHearingId(hearingId, SOURCE_EXEMPT_SAB);
            // response still echoes the caller's label
            assertEquals("CROWN_FB_ADJOURN", response.source());
        }

        private CrownFallbackRequest validRequest(final String hearingId) {
            return new CrownFallbackRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .courtRoomId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.parse(DATE_2026_04_21))
                    .earliestHearingTime("2026-04-21T09:00:00Z")
                    .durationInMinutes(10)
                    .source(CROWN_FB_LIST_2);
        }

        private CourtSchedule buildSession(final String id, final LocalDate date, final boolean isDraft, final String businessType) {
            final CourtSchedule cs = new CourtSchedule();
            cs.setCourtScheduleId(id);
            cs.setSessionDate(date);
            cs.setOuCode("C01CY00");
            cs.setCourtRoomId(VALUE_731816);
            cs.setBusinessType(businessType);
            cs.setDraft(isDraft);
            return cs;
        }
    }

    // ─── AC1: CROWN single-day strict + fallback + idempotency ────────────────

    /* default */
    @Nested
    class CrownSearchAndBook {

        @Test
        void should_rejectSingleDayWithoutSource_when_crownSingleDayHasNoSource() {
            // AC1 — single-day CROWN search-and-book delegates to the fallback engine, which requires a
            // source. A single-day request with no source is rejected (a known single session is a
            // list.hearings-in-sessions case, not search-and-book).
            final String hearingId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 1))
                    .durationInMinutes(360);

            lenient().when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId))
                    .thenReturn(Optional.empty());

            Assertions.assertThrows(
                    uk.gov.moj.cpp.courtscheduler.exception.CrownFallbackInvalidRequestException.class,
                    () -> service.crownSearchAndBook(request));
        }

        @Test
        void should_bookViaFallback_when_crownSingleDayWithSource() {
            // AC1 — single-day with a source books via the existing fallback engine; the response carries
            // the booked courtScheduleId and the CROWN_FB_* source.
            final String hearingId = UUID.randomUUID().toString();
            final String scheduleId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 1))
                    .durationInMinutes(300)
                    .source(CROWN_FB_LIST_2);

            final CourtSchedule session = new CourtSchedule();
            session.setCourtScheduleId(scheduleId);
            session.setSessionDate(LocalDate.of(2026, 9, 1));
            session.setOuCode("C01CY00");
            session.setCourtRoomId(VALUE_731816);

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId))
                    .thenReturn(Optional.empty());
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(),
                    org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(session, false)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(hearingId, response.hearingId());
            assertEquals(scheduleId, response.courtScheduleId());
            assertEquals(CROWN_FB_LIST_2, response.source());
            // flat fallback fields surfaced for single-day (SPRDT-1089)
            assertEquals(VALUE_731816, response.courtRoomId());
            assertEquals(DATE_2026_09_01, response.sessionDate());
            assertEquals(Boolean.FALSE, response.isDraft());
            assertEquals(Boolean.FALSE, response.overbooked());
            verify(courtScheduleRepository).saveBookedSlots(any(), eq(false), eq(false));
        }

        // ─── SPRDT-1539 (H23): single-day request for a hearing that already holds allocated_listings rows ───

        @Test
        void should_answerIdempotentlyWithFullFields_when_oneHeldFinalRowMatchesRequest() {
            // Replaces the old null-field idempotent hit: the held FINAL session is on the requested
            // date in the requested room, so nothing is written and EVERY response field is filled.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate date = LocalDate.of(2026, 9, 1);
            final CourtSchedule held = heldSession(CS_HELD, date, ROOM_A, false);
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, date, ROOM_A, 120);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(heldRow(hearingId, CS_HELD, 120, SOURCE_EXEMPT_SAB)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_HELD))).thenReturn(List.of(held));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(hearingId, response.hearingId());
            assertEquals(CS_HELD, response.courtScheduleId());
            assertEquals(ROOM_A, response.courtRoomId());
            assertEquals(DATE_2026_09_01, response.sessionDate());
            assertNotNull(response.sessionStartTime());
            assertNotNull(response.sessionEndTime());
            assertEquals(120, response.durationInMinutes());
            assertEquals(Boolean.FALSE, response.isDraft());
            assertEquals("CR", response.businessType());
            assertEquals(SOURCE_EXEMPT_SAB, response.source());
            assertEquals(Boolean.FALSE, response.overbooked());
            verifyNoWrites(hearingId);
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any());
        }

        @Test
        void should_answerIdempotentlyWithoutRoom_when_heldDraftRowOnRequestedDateAndNoRoomRequested() {
            // ADR-005: a DRAFT session carries no room in the answer, but its other fields are filled.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate date = LocalDate.of(2026, 9, 1);
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, date, null, 60);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(heldRow(hearingId, CS_HELD, 60, SOURCE_AUTO_CREATE_SAB)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_HELD)))
                    .thenReturn(List.of(heldSession(CS_HELD, date, ROOM_A, true)));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(CS_HELD, response.courtScheduleId());
            assertEquals(null, response.courtRoomId());
            assertEquals(Boolean.TRUE, response.isDraft());
            assertEquals(DATE_2026_09_01, response.sessionDate());
            assertEquals(SOURCE_AUTO_CREATE_SAB, response.source());
            verifyNoWrites(hearingId);
        }

        @Test
        void should_releaseAndBookOneMoveRow_when_heldRowIsOnAnotherDate() {
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate newDate = LocalDate.of(2026, 9, 2);
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, newDate, ROOM_A, 90);
            final CourtSchedule target = heldSession(CS_TARGET, newDate, ROOM_A, false);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(heldRow(hearingId, CS_HELD, 120, SOURCE_EXEMPT_SAB)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_HELD)))
                    .thenReturn(List.of(heldSession(CS_HELD, LocalDate.of(2026, 9, 1), ROOM_A, false)));
            when(courtScheduleRepository.searchCrownFallbackSlots(
                    eq(request.getCourtCentreId()), eq(newDate), eq(90), eq(ROOM_A), isNull()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(target, false)));
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotCaptor = slotCaptor();
            when(courtScheduleRepository.saveBookedSlots(slotCaptor.capture(), eq(false), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(CS_TARGET, response.courtScheduleId());
            assertEquals(MOVE_2, response.source());
            assertEquals(ROOM_A, response.courtRoomId());
            assertEquals("2026-09-02", response.sessionDate());
            assertEquals(90, response.durationInMinutes());
            assertEquals(Boolean.FALSE, response.isDraft());
            assertEquals(Boolean.FALSE, response.overbooked());
            assertEquals(Collections.emptyList(), response.sessions());

            // release the old row(s) FIRST (search already done), then ONE no-release save
            final org.mockito.InOrder order = org.mockito.Mockito.inOrder(courtScheduleRepository);
            order.verify(courtScheduleRepository).searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any());
            order.verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            order.verify(courtScheduleRepository).saveBookedSlots(any(), eq(false), eq(false), eq(false));
            final List<AllocatedSlot> persisted = slotCaptor.getValue();
            assertEquals(1, persisted.size());
            assertEquals(CS_TARGET, persisted.get(0).getCourtScheduleId());
            assertEquals(MOVE_2, persisted.get(0).getSource());
            assertEquals(90, persisted.get(0).getDuration());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
            verify(allocatedListingRepository, org.mockito.Mockito.never()).updateSourceByHearingId(any(), any());
        }

        @Test
        void should_moveOntoFinalSession_when_heldRowIsDraftAndRequestNamesRoomOnSameDate() {
            // unallocated -> allocated: a DRAFT session cannot satisfy a room request, so the search
            // runs and the hearing moves onto the FINAL session in that room.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate date = LocalDate.of(2026, 9, 1);
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, date, ROOM_A, 120);
            final CourtSchedule finalSession = heldSession(CS_TARGET, date, ROOM_A, false);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(heldRow(hearingId, CS_HELD, 120, SOURCE_AUTO_CREATE_SAB)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_HELD)))
                    .thenReturn(List.of(heldSession(CS_HELD, date, ROOM_A, true)));
            when(courtScheduleRepository.searchCrownFallbackSlots(
                    eq(request.getCourtCentreId()), eq(date), eq(120), eq(ROOM_A), isNull()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(finalSession, false)));
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotCaptor = slotCaptor();
            when(courtScheduleRepository.saveBookedSlots(slotCaptor.capture(), eq(false), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(CS_TARGET, response.courtScheduleId());
            assertEquals(Boolean.FALSE, response.isDraft());
            assertEquals(ROOM_A, response.courtRoomId());
            assertEquals(MOVE_2, response.source());
            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            assertEquals(CS_TARGET, slotCaptor.getValue().get(0).getCourtScheduleId());
            assertEquals(MOVE_2, slotCaptor.getValue().get(0).getSource());
        }

        @Test
        void should_notFlagOverbooked_when_searchReturnsTheHearingsOwnDraftSession() {
            // No FINAL session exists in the room, so the fresh-path search falls back to a DRAFT at
            // the room - here the very session the hearing holds. The repository computed
            // overbooked=true from an availability that still counts the hearing's own 360 minutes;
            // the move gives them back, so the answer says false.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate date = LocalDate.of(2026, 9, 1);
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, date, ROOM_A, 360);
            final CourtSchedule heldDraft = heldSession(CS_HELD, date, ROOM_A, true);
            heldDraft.setMaxDuration(360);
            heldDraft.setTotalBooked(360);
            final CourtSchedule sameDraftFromSearch = heldSession(CS_HELD, date, ROOM_A, true);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(heldRow(hearingId, CS_HELD, 360, SOURCE_AUTO_CREATE_SAB)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_HELD))).thenReturn(List.of(heldDraft));
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(sameDraftFromSearch, true)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(Boolean.FALSE, response.overbooked());
            assertEquals(CS_HELD, response.courtScheduleId());
            assertEquals(Boolean.TRUE, response.isDraft());
            assertEquals(null, response.courtRoomId());
            assertEquals(MOVE_2, response.source());
            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
        }

        @Test
        void should_releaseAllAndBookMatchingSessionWithoutSearch_when_twoHeldRowsAndRequestMatchesOne() {
            // An old multi-day block shrinks to one day: both rows are released, the held session
            // that matches the request is booked again, and no search runs.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate day1 = LocalDate.of(2026, 9, 1);
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, day1, ROOM_A, 200);
            final CourtSchedule held1 = heldSession(CS_HELD, day1, ROOM_A, false);
            held1.setMaxDuration(360);
            held1.setTotalBooked(360);
            final CourtSchedule held2 = heldSession(CS_HELD_2, day1.plusDays(1), ROOM_A, false);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(List.of(
                    heldRow(hearingId, CS_HELD, 360, SOURCE_NONPOLICE), heldRow(hearingId, CS_HELD_2, 360, SOURCE_NONPOLICE)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_HELD, CS_HELD_2)))
                    .thenReturn(List.of(held2, held1));
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotCaptor = slotCaptor();
            when(courtScheduleRepository.saveBookedSlots(slotCaptor.capture(), eq(false), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(CS_HELD, response.courtScheduleId());
            assertEquals(MOVE_2, response.source());
            assertEquals(200, response.durationInMinutes());
            // the session's own 360 booked minutes are given back, so 200 fits: not overbooked
            assertEquals(Boolean.FALSE, response.overbooked());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any());
            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            assertEquals(1, slotCaptor.getValue().size());
            assertEquals(CS_HELD, slotCaptor.getValue().get(0).getCourtScheduleId());
            assertEquals(MOVE_2, slotCaptor.getValue().get(0).getSource());
            assertEquals(200, slotCaptor.getValue().get(0).getDuration());
        }

        @Test
        void should_autoCreateSessionAndMove_when_searchFindsNothing() {
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate date = LocalDate.of(2026, 9, 2);
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, date, ROOM_A, 90);
            final CourtSchedule created = heldSession(CS_TARGET, date, ROOM_A, false);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(heldRow(hearingId, CS_HELD, 90, SOURCE_EXEMPT_SAB)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_HELD)))
                    .thenReturn(List.of(heldSession(CS_HELD, LocalDate.of(2026, 9, 1), ROOM_A, false)));
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.empty());
            when(referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(ROOM_A, request.getCourtCentreId()))
                    .thenReturn(Optional.of(referenceDataCourtRoom(ROOM_A)));
            when(courtScheduleRepository.createCrownFallbackSession(any(), any()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(created, false)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(CS_TARGET, response.courtScheduleId());
            assertEquals(MOVE_2, response.source());
            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
        }

        @Test
        void should_throwNoAvailabilityAndWriteNothing_when_nothingFoundAndAutoCreateImpossible() {
            // Auto-create is impossible (no room requested, no reference-data courtroom, no template
            // session, no ouCode): 422 NO_AVAILABILITY [date], the existing allocation stays untouched
            // - nothing released, nothing saved.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate date = LocalDate.of(2026, 9, 2);
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, date, null, 90);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(heldRow(hearingId, CS_HELD, 90, SOURCE_EXEMPT_SAB)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_HELD)))
                    .thenReturn(List.of(heldSession(CS_HELD, LocalDate.of(2026, 9, 1), ROOM_A, false)));
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.empty());
            when(courtScheduleRepository.createCrownFallbackSession(any(), eq(CrownFallbackSessionDetails.unresolved())))
                    .thenReturn(Optional.empty());

            final ExtendMultidayHearingException thrown = Assertions.assertThrows(
                    ExtendMultidayHearingException.class, () -> service.crownSearchAndBook(request));

            assertEquals(ExtendMultidayHearingException.ErrorCode.NO_AVAILABILITY, thrown.getErrorCode());
            assertEquals(List.of(date), thrown.getUnavailableDates());
            verifyNoWrites(hearingId);
        }

        @Test
        void should_refuseWithCourtroomNotFoundAndWriteNothing_when_moveNeedsNewSessionInRoomMissingFromReferenceData() {
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate date = LocalDate.of(2026, 9, 2);
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, date, ROOM_A, 90);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(heldRow(hearingId, CS_HELD, 90, SOURCE_EXEMPT_SAB)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_HELD)))
                    .thenReturn(List.of(heldSession(CS_HELD, LocalDate.of(2026, 9, 1), ROOM_A, false)));
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.empty());
            when(referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(ROOM_A, request.getCourtCentreId()))
                    .thenReturn(Optional.empty());

            final ExtendMultidayHearingException thrown = Assertions.assertThrows(
                    ExtendMultidayHearingException.class, () -> service.crownSearchAndBook(request));

            assertEquals(ExtendMultidayHearingException.ErrorCode.COURTROOM_NOT_FOUND, thrown.getErrorCode());
            verify(courtScheduleRepository, never()).createCrownFallbackSession(any(), any());
            verifyNoWrites(hearingId);
        }

        @Test
        void should_rejectMoveBeforeAnyWrite_when_heldHearingRequestHasNoDuration() {
            final String hearingId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, LocalDate.of(2026, 9, 2), ROOM_A, 0);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(heldRow(hearingId, CS_HELD, 90, SOURCE_EXEMPT_SAB)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_HELD)))
                    .thenReturn(List.of(heldSession(CS_HELD, LocalDate.of(2026, 9, 1), ROOM_A, false)));

            Assertions.assertThrows(CrownFallbackInvalidRequestException.class, () -> service.crownSearchAndBook(request));
            verifyNoWrites(hearingId);
        }

        @Test
        void should_takeFreshPathUnchanged_when_noRowHeld() {
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate date = LocalDate.of(2026, 9, 1);
            final CrownSearchAndBookRequest request = singleDayRequest(hearingId, date, ROOM_A, 120);
            final CourtSchedule session = heldSession(CS_TARGET, date, ROOM_A, false);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(List.of());
            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.empty());
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(session, false)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(CS_TARGET, response.courtScheduleId());
            assertEquals(CROWN_FB_UPDATE_2, response.source());
            assertEquals(DATE_2026_09_01, response.sessionDate());
            verify(courtScheduleRepository).saveBookedSlots(any(), eq(false), eq(false));
            verify(allocatedListingRepository).updateSourceByHearingId(hearingId, SOURCE_EXEMPT_SAB);
            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).getCourtSchedulesByIdList(any());
        }

        private void verifyNoWrites(final String hearingId) {
            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(hearingId);
            verify(courtScheduleRepository, org.mockito.Mockito.never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).saveBookedSlots(any(), anyBoolean(), anyBoolean(), anyBoolean());
        }

        @SuppressWarnings(UNCHECKED)
        private org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotCaptor() {
            return org.mockito.ArgumentCaptor.forClass(List.class);
        }

        private CrownSearchAndBookRequest singleDayRequest(final String hearingId, final LocalDate date,
                                                           final String courtRoomId, final int durationInMinutes) {
            return new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(date)
                    .courtRoomId(courtRoomId)
                    .durationInMinutes(durationInMinutes)
                    .source(CROWN_FB_UPDATE_2);
        }

        private AllocatedListing heldRow(final String hearingId, final String courtScheduleId,
                                         final int duration, final String source) {
            final AllocatedListing row = new AllocatedListing();
            row.setHearingId(hearingId);
            row.setCourtScheduleId(courtScheduleId);
            row.setDuration(duration);
            row.setSource(source);
            return row;
        }

        /** A full-fields session as {@code getCourtSchedulesByIdList} returns it (room UUID, draft flag, times). */
        private CourtSchedule heldSession(final String id, final LocalDate date, final String roomId, final boolean draft) {
            final CourtSchedule session = buildSessionOn(date, 360, 0, false, id);
            session.setCourtRoomId(roomId);
            session.setDraft(draft);
            session.setBusinessType("CR");
            session.setSessionStartTime(java.time.OffsetDateTime.parse(date + "T10:00:00Z"));
            session.setSessionEndTime(java.time.OffsetDateTime.parse(date + "T16:00:00Z"));
            return session;
        }

        @Test
        void should_bookFreshMultiDay_when_everyDayIsFullAndOverbookingNotAllowed() {
            // F1 (court-calendar always-assign rule) on the LIVE path: listing's multiday update
            // arrives here via POST /hearings/{id} crown.search.and.book. Both candidate days are
            // fully booked with is_overbooking_allowed=false — the booking must proceed anyway
            // (overbooked days are advisorily logged), never return empty.
            final String anchorId = UUID.randomUUID().toString();
            final String hearingId = UUID.randomUUID().toString();
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> candidates = List.of(
                    buildSessionOn(LocalDate.of(2026, 9, 7), 360, 360, false, anchorId),
                    buildSession(LocalDate.of(2026, 9, 8), 360, 360, false));

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .courtScheduleId(anchorId)
                    .durationInMinutes(720);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(List.of());
            when(courtScheduleRepository.findConsecutiveSessions(anchorId, 2)).thenReturn(candidates);
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(2, response.sessions().size());
            verify(courtScheduleRepository).saveBookedSlots(any(), eq(false), eq(false));
        }

        @Test
        void should_bookMultiDayMove_when_targetDaysAreFullAndOverbookingNotAllowed() {
            // F1 on the MOVE leg: the hearing already holds an allocation elsewhere and is moved to
            // an anchor whose run is fully booked by OTHER hearings, overbooking disallowed. The
            // move must still book (release-then-book), not leave the hearing on its old days.
            final String anchorId = UUID.randomUUID().toString();
            final String hearingId = UUID.randomUUID().toString();
            final String oldScheduleId = UUID.randomUUID().toString();

            final AllocatedListing existing = new AllocatedListing();
            existing.setHearingId(hearingId);
            existing.setCourtScheduleId(oldScheduleId);
            existing.setDuration(360);

            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule oldSession =
                    buildSessionOn(LocalDate.of(2026, 9, 1), 360, 360, false, oldScheduleId);
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> candidates = List.of(
                    buildSessionOn(LocalDate.of(2026, 9, 7), 360, 360, false, anchorId),
                    buildSession(LocalDate.of(2026, 9, 8), 360, 360, false));

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .courtScheduleId(anchorId)
                    .durationInMinutes(720);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(List.of(existing));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(oldScheduleId)))
                    .thenReturn(List.of(oldSession));
            when(courtScheduleRepository.findConsecutiveSessions(anchorId, 2)).thenReturn(candidates);
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(2, response.sessions().size());
            assertEquals(MOVE_2, response.source());
            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            verify(courtScheduleRepository).saveBookedSlots(any(), eq(false), eq(false));
        }

        @Test
        void should_bookConsecutiveWeekdaysFromAnchor_when_crownMultiDayWithCourtScheduleId() {
            // AC2 — multi-day with anchor: durationInMinutes > 360, courtScheduleId present
            // daysNeeded = ceil(1080/360) = 3; expects findConsecutiveSessions called with anchorId, 3
            final String anchorId = UUID.randomUUID().toString();
            final String hearingId = UUID.randomUUID().toString();
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> candidates =
                    buildConsecutiveSessions(LocalDate.of(2026, 9, 7), 3);

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .courtScheduleId(anchorId)
                    .durationInMinutes(1080);

            lenient().when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId))
                    .thenReturn(Optional.empty());
            lenient().when(courtScheduleRepository.findConsecutiveSessions(anchorId, 3))
                    .thenReturn(candidates);
            lenient().when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);
            verify(courtScheduleRepository).findConsecutiveSessions(anchorId, 3);
            assertEquals(3, response.sessions().size());
        }

        @Test
        void should_throwSlotsBookException_when_crownPersistFails() {
            // A persist failure must surface (not be swallowed as an empty/"no slot" result).
            final String anchorId = UUID.randomUUID().toString();
            final String hearingId = UUID.randomUUID().toString();
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> candidates =
                    buildConsecutiveSessions(LocalDate.of(2026, 9, 7), 3);

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .courtScheduleId(anchorId)
                    .durationInMinutes(1080);

            lenient().when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId))
                    .thenReturn(Optional.empty());
            lenient().when(courtScheduleRepository.findConsecutiveSessions(anchorId, 3))
                    .thenReturn(candidates);
            lenient().when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("db down").success(false));

            Assertions.assertThrows(
                    uk.gov.moj.cpp.courtscheduler.exception.SlotsBookException.class,
                    () -> service.crownSearchAndBook(request));
        }

        @Test
        void should_searchCourtCentreForConsecutiveRoom_when_crownMultiDayNoAnchor() {
            // AC3 — multi-day no anchor: durationInMinutes > 360, no courtScheduleId
            // Expects repository method: findConsecutiveDurationBasedSessionsForCentre(courtCentreId, hearingDate, daysNeeded)
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> candidates =
                    buildConsecutiveSessions(LocalDate.of(2026, 9, 7), 2);

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(courtCentreId)
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .durationInMinutes(720); // daysNeeded = ceil(720/360) = 2

            lenient().when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId))
                    .thenReturn(Optional.empty());
            lenient().when(courtScheduleRepository.findConsecutiveDurationBasedSessionsForCentre(courtCentreId, LocalDate.of(2026, 9, 7), 2))
                    .thenReturn(candidates);
            lenient().when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);
            verify(courtScheduleRepository).findConsecutiveDurationBasedSessionsForCentre(courtCentreId, LocalDate.of(2026, 9, 7), 2);
            assertEquals(2, response.sessions().size());
        }

        @Test
        void should_computeDaysNeededAsCeil_when_duration361() {
            // AC6 — threshold: 361 mins => ceil(361/360) = 2 days => multi-day path
            // daysNeeded must equal 2, not 1 (no floor/truncation)
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> candidates =
                    buildConsecutiveSessions(LocalDate.of(2026, 9, 8), 2);

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(courtCentreId)
                    .hearingDate(LocalDate.of(2026, 9, 8))
                    .durationInMinutes(361);

            lenient().when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId))
                    .thenReturn(Optional.empty());
            lenient().when(courtScheduleRepository.findConsecutiveDurationBasedSessionsForCentre(courtCentreId, LocalDate.of(2026, 9, 8), 2))
                    .thenReturn(candidates);
            lenient().when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            service.crownSearchAndBook(request);
            verify(courtScheduleRepository).findConsecutiveDurationBasedSessionsForCentre(courtCentreId, LocalDate.of(2026, 9, 8), 2);
        }

        @Test
        void should_treatAs_singleDay_when_duration360() {
            // AC6 — exactly 360 mins with no date range => single-day path (delegates to fallback), NOT multi-day.
            // Neither consecutive search may be called.
            final String hearingId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 8))
                    .durationInMinutes(360)
                    .source(CROWN_FB_LIST_2);

            final CourtSchedule session = new CourtSchedule();
            session.setCourtScheduleId(UUID.randomUUID().toString());
            session.setSessionDate(LocalDate.of(2026, 9, 8));
            session.setOuCode("C01CY00");
            session.setCourtRoomId(VALUE_731816);

            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId))
                    .thenReturn(Optional.empty());
            when(courtScheduleRepository.searchCrownFallbackSlots(any(), any(),
                    org.mockito.ArgumentMatchers.anyInt(), any(), any()))
                    .thenReturn(Optional.of(new CrownFallbackSearchResult(session, false)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            service.crownSearchAndBook(request);

            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .findConsecutiveSessions(any(), org.mockito.Mockito.anyInt());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .findConsecutiveDurationBasedSessionsForCentre(any(), any(), org.mockito.Mockito.anyInt());
        }

        @Test
        void should_treatAsMultiDay_when_dateRangeOnlyEndDateAfterStart() {
            // AC6 — date-range form: endDate > hearingDate, durationInMinutes absent => multi-day
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(courtCentreId)
                    .hearingDate(LocalDate.of(2026, 9, 8))
                    .endDate(LocalDate.of(2026, 9, 10)); // no durationInMinutes

            lenient().when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId))
                    .thenReturn(Optional.empty());

            service.crownSearchAndBook(request);

            // date range 8..10 Sep (inclusive) => 3 days => no-anchor multi-day centre search
            verify(courtScheduleRepository).findConsecutiveDurationBasedSessionsForCentre(
                    eq(courtCentreId), eq(LocalDate.of(2026, 9, 8)), eq(3));
        }

        // ─── STE bug: multi-day MOVE via existing allocated_listings rows ────

        @Test
        void should_moveHearing_when_multiDayAnchorNotAmongExistingAllocations() {
            // Live STE bug (ns-ste-ccm-34): a CROWN multi-day hearing already has allocated_listings
            // rows (created UNALLOCATED, one per day) and is re-searched with a NEW anchor that is
            // NOT one of those rows (e.g. update-hearing-for-listing picked a different FINAL
            // session). Must release ALL existing rows, book the new consecutive run, and tag the
            // new rows source=MOVE — NOT short-circuit with emptyList sessions.
            final String hearingId = UUID.randomUUID().toString();
            final String anchorId = UUID.randomUUID().toString();
            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocation(hearingId, CS_OLD_DAY1),
                    existingAllocation(hearingId, CS_OLD_DAY2),
                    existingAllocation(hearingId, CS_OLD_DAY3));
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> newCandidates =
                    buildConsecutiveSessions(LocalDate.of(2026, 9, 7), 3); // Mon, Tue, Wed

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .courtScheduleId(anchorId)
                    .durationInMinutes(1080);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            // Anchor is unrelated to any existing row, so its (unsorted) date doesn't matter here.
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_OLD_DAY1, CS_OLD_DAY2, CS_OLD_DAY3)))
                    .thenReturn(buildConsecutiveSessions(LocalDate.of(2026, 6, 1), 3));
            when(courtScheduleRepository.findConsecutiveSessions(anchorId, 3)).thenReturn(newCandidates);
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotsCaptor =
                    org.mockito.ArgumentCaptor.captor();
            verify(courtScheduleRepository).saveBookedSlots(slotsCaptor.capture(), eq(false), eq(false));
            assertTrue(slotsCaptor.getValue().stream().allMatch(s -> MOVE_2.equals(s.getSource())));
            verify(allocatedListingRepository, org.mockito.Mockito.never()).updateSourceByHearingId(any(), any());
            assertEquals(3, response.sessions().size());
            assertEquals(MOVE_2, response.source());
        }

        @Test
        void should_moveHearing_when_multiDayNoAnchorButExistingAllocationsPresent() {
            // Same bug, no-anchor form: update-hearing-for-listing re-searches the whole centre
            // (no anchor) for a hearing that already has allocated_listings rows. Absence of an
            // anchor can never be a "same allocation" retry, so this is also a MOVE.
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocation(hearingId, CS_OLD_DAY1),
                    existingAllocation(hearingId, CS_OLD_DAY2));
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> newCandidates =
                    buildConsecutiveSessions(LocalDate.of(2026, 9, 7), 2); // Mon, Tue

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(courtCentreId)
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .durationInMinutes(720);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.findConsecutiveDurationBasedSessionsForCentre(courtCentreId, LocalDate.of(2026, 9, 7), 2))
                    .thenReturn(newCandidates);
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotsCaptor =
                    org.mockito.ArgumentCaptor.captor();
            verify(courtScheduleRepository).saveBookedSlots(slotsCaptor.capture(), eq(false), eq(false));
            assertTrue(slotsCaptor.getValue().stream().allMatch(s -> MOVE_2.equals(s.getSource())));
            verify(allocatedListingRepository, org.mockito.Mockito.never()).updateSourceByHearingId(any(), any());
            assertEquals(2, response.sessions().size());
            assertEquals(MOVE_2, response.source());
        }

        @Test
        void should_moveHearing_when_multiDayAnchorIsLaterDayInExistingBlock() {
            // Live STE bug (hearing 00b7b8bd/072b7512): hearing booked [07-03,07-06,07-07]; a
            // legitimate MOVE re-anchors at 07-06 — a CONTINUATION day of the existing block, not
            // its first (earliest) day. The retry guard must be anchor-strict: idempotent ONLY when
            // the anchor equals the block's FIRST session. Anchoring on a later day of the SAME
            // block is still a genuine move — release the old block and book a fresh consecutive
            // run starting at the anchor's date.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate day1 = LocalDate.of(2026, 7, 3); // Friday
            final LocalDate day2 = LocalDate.of(2026, 7, 6); // Monday (next business day)
            final LocalDate day3 = LocalDate.of(2026, 7, 7); // Tuesday
            final String csDay1 = CS_OLD_DAY1;
            final String csDay2 = CS_OLD_DAY2;
            final String csDay3 = CS_OLD_DAY3;

            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocation(hearingId, csDay1),
                    existingAllocation(hearingId, csDay2),
                    existingAllocation(hearingId, csDay3));
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> existingSessions = List.of(
                    buildSessionWithId(day1, csDay1),
                    buildSessionWithId(day2, csDay2),
                    buildSessionWithId(day3, csDay3));
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> newCandidates =
                    buildConsecutiveSessions(day2, 3); // [07-06, 07-07, 07-08]

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(day2)
                    .courtScheduleId(csDay2)
                    .durationInMinutes(1080);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(csDay1, csDay2, csDay3)))
                    .thenReturn(existingSessions);
            when(courtScheduleRepository.findConsecutiveSessions(csDay2, 3)).thenReturn(newCandidates);
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotsCaptor =
                    org.mockito.ArgumentCaptor.captor();
            verify(courtScheduleRepository).saveBookedSlots(slotsCaptor.capture(), eq(false), eq(false));
            assertTrue(slotsCaptor.getValue().stream().allMatch(s -> MOVE_2.equals(s.getSource())));
            verify(allocatedListingRepository, org.mockito.Mockito.never()).updateSourceByHearingId(any(), any());
            assertEquals(3, response.sessions().size());
            assertEquals(MOVE_2, response.source());
            assertEquals(day2, response.sessions().get(0).getSessionDate());
        }

        @Test
        void should_returnExistingBookedSessions_when_multiDayAnchorAlreadyAllocated() {
            // Genuine retry: the requested anchor IS already one of the hearing's booked days.
            // Must stay idempotent (no release, no re-book) but return the EXISTING booked
            // sessions, not emptyList, so the caller's enrichment doesn't collapse.
            final String hearingId = UUID.randomUUID().toString();
            final String anchorId = "cs-existing-day1";
            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocation(hearingId, anchorId),
                    existingAllocation(hearingId, CS_EXISTING_DAY2),
                    existingAllocation(hearingId, "cs-existing-day3"));
            // Anchor must equal the block's FIRST (earliest) session under the anchor-strict check,
            // so give the mocked sessions matching ids/dates rather than unrelated random ids.
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> existingSessions = List.of(
                    buildSessionWithId(LocalDate.of(2026, 9, 7), anchorId),
                    buildSessionWithId(LocalDate.of(2026, 9, 8), CS_EXISTING_DAY2),
                    buildSessionWithId(LocalDate.of(2026, 9, 9), "cs-existing-day3"));

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .courtScheduleId(anchorId)
                    .durationInMinutes(1080);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(
                    List.of(anchorId, CS_EXISTING_DAY2, "cs-existing-day3")))
                    .thenReturn(existingSessions);
            // SPRDT-1273: same start date → resize family, delegated to the extend/shrink service,
            // which no-ops here (requested 1080 mins = 3 business days = the existing block).
            when(extendMultidayHearingService.extend(
                    eq(hearingId), eq(LocalDate.of(2026, 9, 7)), eq(LocalDate.of(2026, 9, 9)),
                    eq(1080), isNull(), isNull(), eq(360)))
                    .thenReturn(new ArrayList<>(existingSessions));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
            assertEquals(anchorId, response.courtScheduleId());
            assertEquals(3, response.sessions().size());
        }

        @Test
        void should_leaveExistingAllocationIntact_when_multiDayMoveFindsNoQualifyingRun() {
            // A MOVE search that finds nothing must NOT release the prior allocation — a search
            // miss can never orphan the hearing (mirrors moveHearingToPastDate's search-before-release
            // ordering).
            final String hearingId = UUID.randomUUID().toString();
            final String anchorId = UUID.randomUUID().toString();
            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocation(hearingId, CS_OLD_DAY1),
                    existingAllocation(hearingId, CS_OLD_DAY2),
                    existingAllocation(hearingId, CS_OLD_DAY3));

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .courtScheduleId(anchorId)
                    .durationInMinutes(1080);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            // Anchor is unrelated to any existing row, so its (unsorted) date doesn't matter here.
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_OLD_DAY1, CS_OLD_DAY2, CS_OLD_DAY3)))
                    .thenReturn(buildConsecutiveSessions(LocalDate.of(2026, 6, 1), 3));
            when(courtScheduleRepository.findConsecutiveSessions(anchorId, 3))
                    .thenReturn(buildConsecutiveSessions(LocalDate.of(2026, 9, 7), 1)); // only 1 of 3 needed

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
            verify(allocatedListingRepository, org.mockito.Mockito.never())
                    .updateSourceByHearingId(any(), any());
            assertTrue(response.sessions().isEmpty());
        }

        // ─── SPRDT-1572: a no-run MOVE of an ALLOCATED block edited with a courtroom → 422 ────

        @Test
        void should_reject422WithMissingDates_when_allocatedBlockMoveWithCourtRoomFindsNoRun() {
            // The Court Calendar issue-1 shape: the hearing holds a FINAL session; the user converts it
            // to 2 days anchored on a session of ANOTHER business type that exists on day 1 only.
            final String hearingId = UUID.randomUUID().toString();
            final String anchorId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .courtRoomId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2027, 1, 11))
                    .endDate(LocalDate.of(2027, 1, 12))
                    .courtScheduleId(anchorId)
                    .durationInMinutes(720);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(existingAllocation(hearingId, CS_OLD_DAY1)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_OLD_DAY1)))
                    .thenReturn(List.of(buildSessionWithId(LocalDate.of(2027, 1, 11), CS_OLD_DAY1)));
            when(courtScheduleRepository.findConsecutiveSessions(anchorId, 2))
                    .thenReturn(List.of(buildSessionWithId(LocalDate.of(2027, 1, 11), anchorId)));

            final ExtendMultidayHearingException thrown = Assertions.assertThrows(
                    ExtendMultidayHearingException.class, () -> service.crownSearchAndBook(request));

            assertEquals(ExtendMultidayHearingException.ErrorCode.NO_AVAILABILITY, thrown.getErrorCode());
            assertEquals(List.of(LocalDate.of(2027, 1, 12)), thrown.getUnavailableDates());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        @Test
        void should_reject422ForTheWholeWindow_when_allocatedHearingRescheduledToANewStartWithoutAnyRun() {
            // MOVE by a changed start date (no anchor): the courtroom search finds no FINAL run at all.
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final String courtRoomId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(courtCentreId)
                    .courtRoomId(courtRoomId)
                    .hearingDate(LocalDate.of(2026, 9, 11)) // Friday: the window skips the weekend
                    .durationInMinutes(720);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(List.of(
                    existingAllocation(hearingId, CS_OLD_DAY1), existingAllocation(hearingId, CS_OLD_DAY2)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_OLD_DAY1, CS_OLD_DAY2)))
                    .thenReturn(buildConsecutiveSessions(LocalDate.of(2026, 6, 1), 2));
            when(courtScheduleRepository.findConsecutiveDurationBasedSessionsInCourtRoom(
                    courtCentreId, LocalDate.of(2026, 9, 11), 2, courtRoomId, true))
                    .thenReturn(List.of());

            final ExtendMultidayHearingException thrown = Assertions.assertThrows(
                    ExtendMultidayHearingException.class, () -> service.crownSearchAndBook(request));

            assertEquals(List.of(LocalDate.of(2026, 9, 11), LocalDate.of(2026, 9, 14)), thrown.getUnavailableDates());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
        }

        @Test
        void should_searchOnlyTheRequestedCourtRoom_when_freshCrownMultiDayRequestHasNoAnchor() {
            // SPRDT-1539: a no-anchor request that names a courtroom books a run in that courtroom,
            // never a run the centre-wide search finds in another room.
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final String courtRoomId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(courtCentreId)
                    .courtRoomId(courtRoomId)
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .durationInMinutes(720);

            when(courtScheduleRepository.findConsecutiveDurationBasedSessionsInCourtRoom(
                    courtCentreId, LocalDate.of(2026, 9, 7), 2, courtRoomId, false))
                    .thenReturn(buildConsecutiveSessions(LocalDate.of(2026, 9, 7), 2));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(2, response.sessions().size());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .findConsecutiveDurationBasedSessionsForCentre(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        }

        @Test
        void should_moveAnAllocatedBlockOnlyOntoFinalSessionsOfTheRequestedCourtRoom_when_noAnchor() {
            // SPRDT-1539: the no-anchor MOVE of an allocated block (a changed start date, or a
            // stale first day on listing's side) stays in the named courtroom and on FINAL sessions.
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final String courtRoomId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(courtCentreId)
                    .courtRoomId(courtRoomId)
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .durationInMinutes(720);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(List.of(
                    existingAllocation(hearingId, CS_OLD_DAY1), existingAllocation(hearingId, CS_OLD_DAY2)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_OLD_DAY1, CS_OLD_DAY2)))
                    .thenReturn(buildConsecutiveSessions(LocalDate.of(2026, 6, 1), 2));
            when(courtScheduleRepository.findConsecutiveDurationBasedSessionsInCourtRoom(
                    courtCentreId, LocalDate.of(2026, 9, 7), 2, courtRoomId, true))
                    .thenReturn(buildConsecutiveSessions(LocalDate.of(2026, 9, 7), 2));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(MOVE_2, response.source());
            assertEquals(2, response.sessions().size());
            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .findConsecutiveDurationBasedSessionsForCentre(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        }

        @Test
        void should_moveADraftBlockWithinTheRequestedCourtRoomInAnyDraftState_when_noAnchor() {
            // A draft (unallocated) block is not held to FINAL sessions: allocating it is the point.
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final String courtRoomId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(courtCentreId)
                    .courtRoomId(courtRoomId)
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .durationInMinutes(720);
            final CourtSchedule draftDay = buildSessionWithId(LocalDate.of(2026, 6, 1), CS_OLD_DAY1);
            draftDay.setDraft(true);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(existingAllocation(hearingId, CS_OLD_DAY1)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_OLD_DAY1))).thenReturn(List.of(draftDay));
            when(courtScheduleRepository.findConsecutiveDurationBasedSessionsInCourtRoom(
                    courtCentreId, LocalDate.of(2026, 9, 7), 2, courtRoomId, false))
                    .thenReturn(buildConsecutiveSessions(LocalDate.of(2026, 9, 7), 2));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertEquals(2, response.sessions().size());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .findConsecutiveDurationBasedSessionsForCentre(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        }

        @Test
        void should_returnEmpty_when_draftBlockMoveWithCourtRoomFindsNoRun() {
            // Unallocated (draft) block being allocated from the Court Calendar: out of SPRDT-1572's
            // scope, keeps the empty answer even though a courtroom is named.
            final String hearingId = UUID.randomUUID().toString();
            final String anchorId = UUID.randomUUID().toString();
            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .courtRoomId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2027, 1, 11))
                    .courtScheduleId(anchorId)
                    .durationInMinutes(720);
            final CourtSchedule draftDay = buildSessionWithId(LocalDate.of(2027, 1, 11), CS_OLD_DAY1);
            draftDay.setDraft(true);

            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(existingAllocation(hearingId, CS_OLD_DAY1)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_OLD_DAY1))).thenReturn(List.of(draftDay));
            when(courtScheduleRepository.findConsecutiveSessions(anchorId, 2))
                    .thenReturn(List.of(buildSessionWithId(LocalDate.of(2027, 1, 11), anchorId)));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            assertTrue(response.sessions().isEmpty());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
        }

        @Test
        void should_moveHearing_when_newRunOverlapsHearingsOwnCurrentlyOccupiedDays() {
            // Realistic version of the above scenario: totalBooked is a live SUM(duration) over
            // allocated_listings, so until the OLD rows are actually released, a re-searched candidate
            // that happens to be one of the hearing's own current days comes back fully consumed
            // (totalBooked == maxDuration) by that same not-yet-released booking. The availability
            // check must not reject the day for that reason alone — reclaimHearingsOwnCapacity nets
            // out the hearing's own not-yet-released contribution before the check runs.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate day1 = LocalDate.of(2026, 7, 3);
            final LocalDate day2 = LocalDate.of(2026, 7, 6);
            final LocalDate day3 = LocalDate.of(2026, 7, 7);
            final LocalDate day4 = LocalDate.of(2026, 7, 8);
            final String csDay1 = CS_OLD_DAY1;
            final String csDay2 = CS_OLD_DAY2;
            final String csDay3 = CS_OLD_DAY3;
            final String csDay4 = "cs-new-day4";

            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocationWithDuration(hearingId, csDay1, 360),
                    existingAllocationWithDuration(hearingId, csDay2, 360),
                    existingAllocationWithDuration(hearingId, csDay3, 360));
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> existingSessions = List.of(
                    buildSessionWithId(day1, csDay1),
                    buildSessionWithId(day2, csDay2),
                    buildSessionWithId(day3, csDay3));

            // Re-search finds day2/day3 STILL showing fully booked (their own not-yet-released 360
            // mins), plus a fresh day4 with full availability.
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule fullyOccupiedDay2 =
                    buildSession(day2, 360, 360, false);
            fullyOccupiedDay2.setCourtScheduleId(csDay2);
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule fullyOccupiedDay3 =
                    buildSession(day3, 360, 360, false);
            fullyOccupiedDay3.setCourtScheduleId(csDay3);
            final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule freshDay4 = buildSessionWithId(day4, csDay4);
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> newCandidates =
                    List.of(fullyOccupiedDay2, fullyOccupiedDay3, freshDay4);

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(day2)
                    .courtScheduleId(csDay2)
                    .durationInMinutes(1080);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(csDay1, csDay2, csDay3)))
                    .thenReturn(existingSessions);
            when(courtScheduleRepository.findConsecutiveSessions(csDay2, 3)).thenReturn(newCandidates);
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            verify(courtScheduleRepository).saveBookedSlots(any(), eq(false), eq(false));
            assertEquals(3, response.sessions().size());
            assertEquals(MOVE_2, response.source());
        }

        // ─── SPRDT-1273: with existing rows the decision is hearing-state-driven. Same start
        // date = RESIZE, delegated to ExtendMultidayHearingService: EXTEND books only the tail
        // days (existing rows and their rooms untouched), SHRINK releases only the tail rows,
        // and an unchanged end date is a no-op that returns the current block. A different
        // start date is a MOVE (release + reclaim + re-book). ───

        @Test
        void should_extendSingleDayHearingToMultiDay_when_sameStartRequestsMoreDays() {
            // Hearing holds ONE allocated_listings row (its single-day booking on 2026-07-20);
            // update-hearing-for-listing requests 720 mins (2 days) from the same start date.
            // RESIZE → extend: the existing row is untouched and only the tail day is booked.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate day1 = LocalDate.of(2026, 7, 20); // Monday
            final LocalDate day2 = LocalDate.of(2026, 7, 21); // Tuesday
            final String anchorId = CS_OWN_DAY1;

            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocationWithDuration(hearingId, anchorId, 360));
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> existingSessions = List.of(
                    buildSessionWithId(day1, anchorId));

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(day1)
                    .courtScheduleId(anchorId)
                    .durationInMinutes(720);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(anchorId)))
                    .thenReturn(existingSessions);
            when(extendMultidayHearingService.extend(eq(hearingId), eq(day1), eq(day2), eq(720), isNull(), isNull(), eq(360)))
                    .thenReturn(new ArrayList<>(List.of(
                            buildSessionWithId(day1, anchorId),
                            buildSessionWithId(day2, "cs-new-day2"))));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            // The resize never releases the block wholesale — that was the SPRDT-1273 bug.
            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(extendMultidayHearingService).extend(eq(hearingId), eq(day1), eq(day2), eq(720), isNull(), isNull(), eq(360));
            assertEquals(2, response.sessions().size());
            assertEquals(anchorId, response.sessions().get(0).getCourtScheduleId());
            assertEquals(day1, response.sessions().get(0).getSessionDate());
            assertEquals(day2, response.sessions().get(1).getSessionDate());
        }

        @Test
        void should_moveNotResize_when_sameStartButAnchorOutsideExistingBlock() {
            // The unallocated→allocated flow: the hearing holds DRAFT sessions and the update
            // anchors on a NEW (final) session for the SAME start date. The caller is choosing
            // different sessions — a MOVE. A resize here would no-op (same size) and silently
            // swallow the allocation.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate day1 = LocalDate.of(2026, 9, 7);
            final LocalDate day2 = LocalDate.of(2026, 9, 8);
            final String draftDay1 = "cs-draft-day1";
            final String draftDay2 = "cs-draft-day2";
            final String newFinalAnchor = "cs-final-day1";

            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocationWithDuration(hearingId, draftDay1, 360),
                    existingAllocationWithDuration(hearingId, draftDay2, 360));
            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(draftDay1, draftDay2)))
                    .thenReturn(List.of(buildSessionWithId(day1, draftDay1), buildSessionWithId(day2, draftDay2)));
            when(courtScheduleRepository.findConsecutiveSessions(newFinalAnchor, 2))
                    .thenReturn(List.of(
                            buildSessionWithId(day1, newFinalAnchor),
                            buildSessionWithId(day2, "cs-final-day2")));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(day1)
                    .courtScheduleId(newFinalAnchor)
                    .durationInMinutes(720);

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            verify(extendMultidayHearingService, org.mockito.Mockito.never())
                    .extend(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
            verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            assertEquals(2, response.sessions().size());
            assertEquals(MOVE_2, response.source());
        }

        @Test
        void should_passRequestedCourtRoom_when_resizeCarriesMainCourtRoomId() {
            // SPRDT-1273: the submitted main courtroom travels to the extend service so the tail
            // days are booked into it (not into the anchor session's room).
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate day1 = LocalDate.of(2026, 7, 20);
            final LocalDate day2 = LocalDate.of(2026, 7, 21);
            final String anchorId = CS_OWN_DAY1;
            final String mainRoom = "731816c1-5ee4-373a-9bda-840e13a5bcb0";

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(List.of(
                    existingAllocationWithDuration(hearingId, anchorId, 360)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(anchorId)))
                    .thenReturn(List.of(buildSessionWithId(day1, anchorId)));
            when(extendMultidayHearingService.extend(eq(hearingId), eq(day1), eq(day2), eq(720), eq(mainRoom), isNull(), eq(360)))
                    .thenReturn(new ArrayList<>(List.of(
                            buildSessionWithId(day1, anchorId),
                            buildSessionWithId(day2, "cs-new-day2"))));

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(day1)
                    .courtScheduleId(anchorId)
                    .courtRoomId(mainRoom)
                    .durationInMinutes(720);

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            verify(extendMultidayHearingService).extend(eq(hearingId), eq(day1), eq(day2), eq(720), eq(mainRoom), isNull(), eq(360));
            assertEquals(2, response.sessions().size());
        }

        @Test
        void should_honourRequestedEndDate_when_resizeSuppliesEndDate() {
            // endDate on the request wins over the duration-derived business-day expansion.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate day1 = LocalDate.of(2026, 7, 20);
            final LocalDate requestedEnd = LocalDate.of(2026, 7, 24);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(List.of(
                    existingAllocationWithDuration(hearingId, CS_OWN_DAY1, 360)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS_OWN_DAY1)))
                    .thenReturn(List.of(buildSessionWithId(day1, CS_OWN_DAY1)));
            when(extendMultidayHearingService.extend(eq(hearingId), eq(day1), eq(requestedEnd), eq(720), isNull(), isNull(), eq(144)))
                    .thenReturn(new ArrayList<>(List.of(buildSessionWithId(day1, CS_OWN_DAY1))));

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(day1)
                    .endDate(requestedEnd)
                    .courtScheduleId("cs-own-day1")
                    .durationInMinutes(720);

            service.crownSearchAndBook(request);

            verify(extendMultidayHearingService).extend(eq(hearingId), eq(day1), eq(requestedEnd), eq(720), isNull(), isNull(), eq(144));
        }

        @Test
        void should_shrinkBlock_when_requestedFewerDaysThanExistingBlock() {
            // Resize in the other direction: a 3-day block re-requested for 720 mins (2 days) from
            // the same start date. Delegated to the extend/shrink service, which releases ONLY the
            // tail row — never the whole block.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate day1 = LocalDate.of(2026, 9, 7);  // Monday
            final LocalDate day2 = LocalDate.of(2026, 9, 8);  // Tuesday
            final LocalDate day3 = LocalDate.of(2026, 9, 9);  // Wednesday
            final String csDay1 = CS_OWN_DAY1;
            final String csDay2 = "cs-own-day2";
            final String csDay3 = "cs-own-day3";

            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocationWithDuration(hearingId, csDay1, 360),
                    existingAllocationWithDuration(hearingId, csDay2, 360),
                    existingAllocationWithDuration(hearingId, csDay3, 360));
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> existingSessions = List.of(
                    buildSessionWithId(day1, csDay1),
                    buildSessionWithId(day2, csDay2),
                    buildSessionWithId(day3, csDay3));

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(day1)
                    .courtScheduleId(csDay1)
                    .durationInMinutes(720);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(csDay1, csDay2, csDay3)))
                    .thenReturn(existingSessions);
            when(extendMultidayHearingService.extend(eq(hearingId), eq(day1), eq(day2), eq(720), isNull(), isNull(), eq(360)))
                    .thenReturn(new ArrayList<>(List.of(
                            buildSessionWithId(day1, csDay1),
                            buildSessionWithId(day2, csDay2))));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
            verify(extendMultidayHearingService).extend(eq(hearingId), eq(day1), eq(day2), eq(720), isNull(), isNull(), eq(360));
            assertEquals(2, response.sessions().size());
        }

        @Test
        void should_stayIdempotent_when_retryMatchesExistingBlockSizeAndAnchor() {
            // Genuine retry of a 2-day booking: same anchor (block's first day) AND same day count
            // (720 mins → 2 days == 2 existing rows). Must short-circuit — no release, no re-book —
            // and return the existing block.
            final String hearingId = UUID.randomUUID().toString();
            final String anchorId = "cs-existing-day1";
            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocation(hearingId, anchorId),
                    existingAllocation(hearingId, CS_EXISTING_DAY2));
            final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> existingSessions = List.of(
                    buildSessionWithId(LocalDate.of(2026, 9, 7), anchorId),
                    buildSessionWithId(LocalDate.of(2026, 9, 8), CS_EXISTING_DAY2));

            final CrownSearchAndBookRequest request = new CrownSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(LocalDate.of(2026, 9, 7))
                    .courtScheduleId(anchorId)
                    .durationInMinutes(720);

            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(anchorId, CS_EXISTING_DAY2)))
                    .thenReturn(existingSessions);
            // Same start + same day count → the extend/shrink service no-ops and hands back the block.
            when(extendMultidayHearingService.extend(
                    eq(hearingId), eq(LocalDate.of(2026, 9, 7)), eq(LocalDate.of(2026, 9, 8)),
                    eq(720), isNull(), isNull(), eq(360)))
                    .thenReturn(new ArrayList<>(existingSessions));

            final CrownSearchAndBookResponse response = service.crownSearchAndBook(request);

            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
            assertEquals(anchorId, response.courtScheduleId());
            assertEquals(2, response.sessions().size());
        }

        private AllocatedListing existingAllocation(final String hearingId, final String courtScheduleId) {
            final AllocatedListing allocation = new AllocatedListing();
            allocation.setHearingId(hearingId);
            allocation.setCourtScheduleId(courtScheduleId);
            allocation.setSource(SOURCE_NONPOLICE);
            return allocation;
        }

        private AllocatedListing existingAllocationWithDuration(
                final String hearingId, final String courtScheduleId, final int duration) {
            final AllocatedListing allocation = existingAllocation(hearingId, courtScheduleId);
            allocation.setDuration(duration);
            return allocation;
        }
    }

    // ─── MAGS search-and-book: one session per request, as on main (SPRDT-1539) ──

    /* default */
    @Nested
    class MagsSearchAndBook {

        private static final LocalDate MAGS_DAY = LocalDate.of(2026, 9, 1);
        private static final String MAGS_SESSION_ID = "cs-mags";

        @Test
        void should_bookSingleDayViaCascade_when_magsSingleDay() {
            // MAGS single-day: team/ccsph2 cascade via searchBookHearingSlots, keyed on the courtCentreId
            // UUID (court_house_id). No sparse search; no isPolice->isSearchUpdate re-search.
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final MagsSearchAndBookRequest request = new MagsSearchAndBookRequest()
                    .hearingId(hearingId)
                    .courtCentreId(courtCentreId)
                    .hearingDate(LocalDate.of(2026, 9, 1))
                    .durationInMinutes(180)
                    .isPolice(true);

            when(courtScheduleRepository.searchBookHearingSlots(any())).thenAnswer(inv -> {
                final List<AllocatedSlot> slots = inv.getArgument(0);
                slots.get(0).setCourtScheduleId("cs-single");
                return true;
            });
            lenient().when(courtScheduleRepository.getCourtSchedulesByIdList(List.of("cs-single")))
                    .thenReturn(List.of(buildSession(LocalDate.of(2026, 9, 1))));

            final MagsSearchAndBookResponse response = service.magsSearchAndBook(request);

            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> captor =
                    org.mockito.ArgumentCaptor.captor();
            verify(courtScheduleRepository).searchBookHearingSlots(captor.capture());
            final AllocatedSlot booked = captor.getValue().get(0);
            assertEquals(courtCentreId, booked.getCourtCentreId());
            assertTrue(booked.getPolice());
            assertEquals(1, response.sessions().size());
        }

        @Test
        void should_bookOneSessionWithTheWholeDuration_when_magsDurationOver360() {
            // Main's behaviour (SPRDT-1539): one session per request through the single-day matcher.
            // 720 minutes go whole onto that session; there is no multi-day run.
            final String courtRoomId = UUID.randomUUID().toString();
            final MagsSearchAndBookRequest request = magsRequest(MAGS_DAY)
                    .courtRoomId(courtRoomId)
                    .durationInMinutes(720)
                    .isPolice(false);
            stubMagsMatcherBooks(MAGS_SESSION_ID);

            final MagsSearchAndBookResponse response = service.magsSearchAndBook(request);

            final AllocatedSlot sent = singleSlotSentToMagsMatcher();
            assertEquals(720, sent.getDuration());
            assertEquals(courtRoomId, sent.getCourtRoomUUId());
            assertEquals(Boolean.FALSE, sent.getPolice());
            verifyNoMultiDayMagsBooking();
            assertEquals(List.of(MAGS_SESSION_ID), sessionIds(response));
        }

        @Test
        void should_ignoreEndDate_when_magsEndDateAfterHearingDate() {
            // endDate is accepted by the contract and ignored, as on main: the hearing date alone is searched.
            final MagsSearchAndBookRequest request = magsRequest(MAGS_DAY)
                    .endDate(MAGS_DAY.plusDays(2))
                    .durationInMinutes(180)
                    .isPolice(false);
            stubMagsMatcherBooks(MAGS_SESSION_ID);

            final MagsSearchAndBookResponse response = service.magsSearchAndBook(request);

            final AllocatedSlot sent = singleSlotSentToMagsMatcher();
            assertEquals(MAGS_DAY.toString(), sent.getSessionDate());
            assertEquals(180, sent.getDuration());
            verifyNoMultiDayMagsBooking();
            assertEquals(List.of(MAGS_SESSION_ID), sessionIds(response));
        }

        @Test
        void should_takeThePoliceCascade_when_magsPoliceDurationOver360() {
            // A police request over 360 minutes takes main's single-day police cascade (isPolice=true on the
            // slot); it is never booked by courtScheduleId through saveBookedSlots.
            final MagsSearchAndBookRequest request = magsRequest(MAGS_DAY)
                    .durationInMinutes(720)
                    .isPolice(true);
            stubMagsMatcherBooks(MAGS_SESSION_ID);

            service.magsSearchAndBook(request);

            final AllocatedSlot sent = singleSlotSentToMagsMatcher();
            assertEquals(Boolean.TRUE, sent.getPolice());
            assertEquals(720, sent.getDuration());
            verifyNoMultiDayMagsBooking();
        }

        @Test
        void should_searchAgain_when_magsHearingAlreadyHoldsABooking() {
            // Main's behaviour: no idempotent short-cut. A hearing that already holds a booking goes through
            // the matcher again, which releases its rows first; the response is the session booked now.
            final MagsSearchAndBookRequest request = magsRequest(MAGS_DAY)
                    .durationInMinutes(180)
                    .isPolice(false);
            final AllocatedListing held = new AllocatedListing();
            held.setHearingId(request.getHearingId());
            held.setCourtScheduleId(MAGS_SESSION_ID);
            // lenient: only the removed guard read it; the stub keeps this test red against that guard
            lenient().when(courtScheduleRepository.findAllocatedListingByHearingId(request.getHearingId()))
                    .thenReturn(Optional.of(held));
            stubMagsMatcherBooks(MAGS_SESSION_ID);

            final MagsSearchAndBookResponse response = service.magsSearchAndBook(request);

            singleSlotSentToMagsMatcher();
            assertEquals(List.of(MAGS_SESSION_ID), sessionIds(response));
        }

        private MagsSearchAndBookRequest magsRequest(final LocalDate hearingDate) {
            return new MagsSearchAndBookRequest()
                    .hearingId(UUID.randomUUID().toString())
                    .courtCentreId(UUID.randomUUID().toString())
                    .hearingDate(hearingDate);
        }

        /** The matcher books the first slot on {@code courtScheduleId}; the re-read returns that session. */
        private void stubMagsMatcherBooks(final String courtScheduleId) {
            when(courtScheduleRepository.searchBookHearingSlots(any())).thenAnswer(inv -> {
                final List<AllocatedSlot> slots = inv.getArgument(0);
                slots.get(0).setCourtScheduleId(courtScheduleId);
                return true;
            });
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(courtScheduleId)))
                    .thenReturn(List.of(buildSessionWithId(MAGS_DAY, courtScheduleId)));
        }

        private AllocatedSlot singleSlotSentToMagsMatcher() {
            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> captor =
                    org.mockito.ArgumentCaptor.forClass(List.class);
            verify(courtScheduleRepository).searchBookHearingSlots(captor.capture());
            assertEquals(1, captor.getValue().size());
            return captor.getValue().get(0);
        }

        private void verifyNoMultiDayMagsBooking() {
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .findConsecutiveDurationBasedSessionsForCentre(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        }

        private List<String> sessionIds(final MagsSearchAndBookResponse response) {
            return response.sessions().stream()
                    .map(CourtSchedule::getCourtScheduleId)
                    .toList();
        }
    }

    // ─── AC7: move-hearing-to-past-date ───────────────────────────────────────

    /* default */
    /* default */
    @Nested
    class ChangeCourtRoomForMultidayHearing {

        @Test
        void should_releaseAndBookOnlyChangedDays_when_validRequest() {
            // d1/d2/d3 currently allocated (room1); request re-allocates d2 and d3 only, onto room2
            // sessions with DIFFERENT per-day durations. d1 is untouched; response reflects d2/d3 only.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate d1 = LocalDate.of(2025, 3, 3);
            final LocalDate d2 = LocalDate.of(2025, 3, 4);
            final LocalDate d3 = LocalDate.of(2025, 3, 5);

            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocation(hearingId, CS1),
                    existingAllocation(hearingId, CS2),
                    existingAllocation(hearingId, CS3));
            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS1, CS2, CS3)))
                    .thenReturn(List.of(
                            buildSessionWithId(d1, CS1),
                            buildSessionWithId(d2, CS2),
                            buildSessionWithId(d3, CS3)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2B, CS3B)))
                    .thenReturn(List.of(
                            buildSessionWithId(d2, CS2B),
                            buildSessionWithId(d3, CS3B)));

            final ChangeCourtRoomForMultidayHearingRequest request = new ChangeCourtRoomForMultidayHearingRequest()
                    .hearingId(hearingId)
                    .days(List.of(
                            new RequestedDay().sessionDate(d2).courtScheduleId(CS2B).durationInMinutes(300),
                            new RequestedDay().sessionDate(d3).courtScheduleId("cs3b").durationInMinutes(200)));

            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotsCaptor =
                    org.mockito.ArgumentCaptor.captor();
            // Booking for changeCourtRoomForMultidayHearing must go through the NO-RELEASE variant
            // (releaseExistingHearingAllocations=false): the service already scoped its own release
            // to just the changed dates via releaseAllocatedListingsForDates, and the plain 3-arg
            // saveBookedSlots would trigger CourtScheduleRepository's internal hearing-wide release,
            // wiping out the untouched day's allocation (the production bug this test guards against).
            when(courtScheduleRepository.saveBookedSlots(slotsCaptor.capture(), eq(false), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final ChangeCourtRoomForMultidayHearingResponse response =
                    service.changeCourtRoomForMultidayHearing(request);

            verify(courtScheduleRepository).releaseAllocatedListingsForDates(hearingId, List.of(d2, d3));
            verify(courtScheduleRepository, org.mockito.Mockito.times(2))
                    .saveBookedSlots(any(), eq(false), eq(false), eq(false));
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());

            final List<AllocatedSlot> booked = slotsCaptor.getAllValues().stream()
                    .flatMap(List::stream).toList();
            assertEquals(2, booked.size());
            assertTrue(booked.stream().anyMatch(s -> CS2B.equals(s.getCourtScheduleId()) && s.getDuration() == 300));
            assertTrue(booked.stream().anyMatch(s -> CS3B.equals(s.getCourtScheduleId()) && s.getDuration() == 200));

            assertEquals("CHANGE_COURT_ROOM_MULTIDAY", response.source());
            assertEquals(hearingId, response.hearingId());
            assertEquals(2, response.allocatedSchedules().size());
            assertEquals(List.of(CS2B, CS3B), response.allocatedSchedules().stream()
                    .map(CourtSchedule::getCourtScheduleId).toList());
        }

        @Test
        void should_beIdempotentNoop_when_targetIsCurrentAllocation() {
            // Requesting d2's OWN current schedule id is a no-op: no release, no persist, but the
            // session still appears in the response.
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate d2 = LocalDate.of(2025, 3, 4);

            final List<AllocatedListing> existingAllocations = List.of(existingAllocation(hearingId, CS2));
            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2)))
                    .thenReturn(List.of(buildSessionWithId(d2, CS2)));

            final ChangeCourtRoomForMultidayHearingRequest request = new ChangeCourtRoomForMultidayHearingRequest()
                    .hearingId(hearingId)
                    .days(List.of(new RequestedDay().sessionDate(d2).courtScheduleId("cs2").durationInMinutes(360)));

            final ChangeCourtRoomForMultidayHearingResponse response =
                    service.changeCourtRoomForMultidayHearing(request);

            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .releaseAllocatedListingsForDates(any(), any());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
            assertEquals(1, response.allocatedSchedules().size());
            assertEquals(CS2, response.allocatedSchedules().get(0).getCourtScheduleId());
        }

        @Test
        void should_throwNoAllocationOnDate_when_hearingHasNoAllocationOnRequestedDate() {
            final String hearingId = UUID.randomUUID().toString();
            final List<AllocatedListing> existingAllocations = List.of(existingAllocation(hearingId, CS1));
            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);

            final ChangeCourtRoomForMultidayHearingRequest request = new ChangeCourtRoomForMultidayHearingRequest()
                    .hearingId(hearingId)
                    .days(List.of(new RequestedDay().sessionDate(LocalDate.of(2025, 3, 6)).courtScheduleId("cs-target").durationInMinutes(300)));

            Assertions.assertThrows(NoAllocationOnDateException.class,
                    () -> service.changeCourtRoomForMultidayHearing(request));

            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .releaseAllocatedListingsForDates(any(), any());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        @Test
        void should_throwNoSessionAvailable_when_targetCourtScheduleIdUnknown() {
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate d2 = LocalDate.of(2025, 3, 4);
            final List<AllocatedListing> existingAllocations = List.of(existingAllocation(hearingId, CS2));
            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2)))
                    .thenReturn(List.of(buildSessionWithId(d2, CS2)));
            // "cs-unknown" is not returned by getCourtSchedulesByIdList (default empty list)

            final ChangeCourtRoomForMultidayHearingRequest request = new ChangeCourtRoomForMultidayHearingRequest()
                    .hearingId(hearingId)
                    .days(List.of(new RequestedDay().sessionDate(d2).courtScheduleId("cs-unknown").durationInMinutes(300)));

            Assertions.assertThrows(NoSessionAvailableException.class,
                    () -> service.changeCourtRoomForMultidayHearing(request));

            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .releaseAllocatedListingsForDates(any(), any());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        @Test
        void should_bookOverbooked_when_targetHasInsufficientCapacityAndOverbookingNotAllowed() {
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate d2 = LocalDate.of(2025, 3, 4);
            final List<AllocatedListing> existingAllocations = List.of(existingAllocation(hearingId, CS2));
            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2)))
                    .thenReturn(List.of(buildSessionWithId(d2, CS2)));
            final CourtSchedule fullSession = buildSessionWithId(d2, CS2B);
            fullSession.setMaxDuration(360);
            fullSession.setTotalBooked(360);
            fullSession.setAvailableDuration(0);
            fullSession.setOverbookingAllowed(false);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2B)))
                    .thenReturn(List.of(fullSession));
            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotsCaptor =
                    org.mockito.ArgumentCaptor.captor();
            when(courtScheduleRepository.saveBookedSlots(slotsCaptor.capture(), eq(false), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final ChangeCourtRoomForMultidayHearingRequest request = new ChangeCourtRoomForMultidayHearingRequest()
                    .hearingId(hearingId)
                    .days(List.of(new RequestedDay().sessionDate(d2).courtScheduleId(CS2B).durationInMinutes(300)));

            final ChangeCourtRoomForMultidayHearingResponse response =
                    service.changeCourtRoomForMultidayHearing(request);

            verify(courtScheduleRepository).releaseAllocatedListingsForDates(hearingId, List.of(d2));
            verify(courtScheduleRepository).saveBookedSlots(any(), eq(false), eq(false), eq(false));
            final List<AllocatedSlot> booked = slotsCaptor.getAllValues().stream()
                    .flatMap(List::stream).toList();
            assertTrue(booked.stream().anyMatch(s -> CS2B.equals(s.getCourtScheduleId())));
            assertTrue(booked.stream().allMatch(s -> "MULTIDAY_COURTROOM_CHANGE".equals(s.getSource())));
            assertEquals("CHANGE_COURT_ROOM_MULTIDAY", response.source());
            assertEquals(1, response.allocatedSchedules().size());
            assertEquals(CS2B, response.allocatedSchedules().get(0).getCourtScheduleId());
        }

        @Test
        void should_bookSlotBasedTargetAsPlainChange_when_aSlotRemains() {
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate d2 = LocalDate.of(2025, 3, 4);
            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(existingAllocation(hearingId, CS2)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2)))
                    .thenReturn(List.of(buildSessionWithId(d2, CS2)));
            final CourtSchedule slotSession = buildSessionWithId(d2, CS2B);
            slotSession.setSlotBased(true);
            slotSession.setMaxSlots(10);
            slotSession.setAvailableSlots(1);
            slotSession.setMaxDuration(0);
            slotSession.setTotalBooked(0);
            slotSession.setAvailableDuration(0);
            slotSession.setOverbookingAllowed(false);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2B)))
                    .thenReturn(List.of(slotSession));
            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotsCaptor =
                    org.mockito.ArgumentCaptor.forClass(List.class);
            when(courtScheduleRepository.saveBookedSlots(slotsCaptor.capture(), eq(false), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final ChangeCourtRoomForMultidayHearingRequest request = new ChangeCourtRoomForMultidayHearingRequest()
                    .hearingId(hearingId)
                    .days(List.of(new RequestedDay().sessionDate(d2).courtScheduleId(CS2B).durationInMinutes(180)));

            service.changeCourtRoomForMultidayHearing(request);

            final List<AllocatedSlot> booked = slotsCaptor.getAllValues().stream()
                    .flatMap(List::stream).toList();
            assertEquals(1, booked.size());
            assertEquals("CHANGE_COURT_ROOM_MULTIDAY", booked.get(0).getSource());
            assertTrue(booked.get(0).getSlotBased());
        }

        @Test
        void should_bookSlotBasedTargetAsOverbooked_when_noSlotRemainsAndOverbookingNotAllowed() {
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate d2 = LocalDate.of(2025, 3, 4);
            when(allocatedListingRepository.findByHearingId(hearingId))
                    .thenReturn(List.of(existingAllocation(hearingId, CS2)));
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2)))
                    .thenReturn(List.of(buildSessionWithId(d2, CS2)));
            final CourtSchedule fullSlotSession = buildSessionWithId(d2, CS2B);
            fullSlotSession.setSlotBased(true);
            fullSlotSession.setMaxSlots(10);
            fullSlotSession.setAvailableSlots(0);
            fullSlotSession.setMaxDuration(0);
            fullSlotSession.setTotalBooked(0);
            fullSlotSession.setAvailableDuration(0);
            fullSlotSession.setOverbookingAllowed(false);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2B)))
                    .thenReturn(List.of(fullSlotSession));
            @SuppressWarnings(UNCHECKED)
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> slotsCaptor =
                    org.mockito.ArgumentCaptor.forClass(List.class);
            when(courtScheduleRepository.saveBookedSlots(slotsCaptor.capture(), eq(false), eq(false), eq(false)))
                    .thenReturn(new Result().msg("").success(true));

            final ChangeCourtRoomForMultidayHearingRequest request = new ChangeCourtRoomForMultidayHearingRequest()
                    .hearingId(hearingId)
                    .days(List.of(new RequestedDay().sessionDate(d2).courtScheduleId(CS2B).durationInMinutes(180)));

            service.changeCourtRoomForMultidayHearing(request);

            final List<AllocatedSlot> booked = slotsCaptor.getAllValues().stream()
                    .flatMap(List::stream).toList();
            assertEquals(1, booked.size());
            assertEquals("MULTIDAY_COURTROOM_CHANGE", booked.get(0).getSource());
            assertTrue(booked.get(0).getSlotBased());
        }

        @Test
        void should_mutateNothing_when_oneOfMultipleDaysIsInvalid() {
            // d2 is valid, d3's target session is unknown => the WHOLE request fails, and NOT EVEN d2
            // is released or booked (validate-all-first).
            final String hearingId = UUID.randomUUID().toString();
            final LocalDate d2 = LocalDate.of(2025, 3, 4);
            final LocalDate d3 = LocalDate.of(2025, 3, 5);
            final List<AllocatedListing> existingAllocations = List.of(
                    existingAllocation(hearingId, CS2), existingAllocation(hearingId, CS3));
            when(allocatedListingRepository.findByHearingId(hearingId)).thenReturn(existingAllocations);
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2, CS3)))
                    .thenReturn(List.of(buildSessionWithId(d2, CS2), buildSessionWithId(d3, CS3)));

            final CourtSchedule validTarget = buildSessionWithId(d2, CS2B);
            // cs3b is unknown (not returned) => target lookup yields null => NoSessionAvailableException
            when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(CS2B, CS3B)))
                    .thenReturn(List.of(validTarget));

            final ChangeCourtRoomForMultidayHearingRequest request = new ChangeCourtRoomForMultidayHearingRequest()
                    .hearingId(hearingId)
                    .days(List.of(
                            new RequestedDay().sessionDate(d2).courtScheduleId(CS2B).durationInMinutes(300),
                            new RequestedDay().sessionDate(d3).courtScheduleId("cs3b").durationInMinutes(300)));

            Assertions.assertThrows(NoSessionAvailableException.class,
                    () -> service.changeCourtRoomForMultidayHearing(request));

            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .releaseAllocatedListingsForDates(any(), any());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        private AllocatedListing existingAllocation(final String hearingId, final String courtScheduleId) {
            final AllocatedListing allocation = new AllocatedListing();
            allocation.setHearingId(hearingId);
            allocation.setCourtScheduleId(courtScheduleId);
            allocation.setSource(SOURCE_NONPOLICE);
            return allocation;
        }
    }

    /**
     * Move-to-past, both jurisdictions - main's MAGISTRATES behaviour restored (SPRDT-1447, ported
     * from main's {@code SlotsUpdateServiceTest.MoveHearingToPastDate}) and applied to CROWN.
     */
    /* default */
    @Nested
    class MoveHearingToPastDate {

        private static final String MAGISTRATES = "MAGISTRATES";
        private static final String CROWN = "CROWN";
        private static final String NINE_AM = "09:00";
        private static final String NOON = "12:00";
        private static final String TEN_AM = "10:00";
        private static final String ELEVEN_AM = "11:00";
        private static final String MAY_FIRST = "2026-05-01";

        @Test
        void shouldBookSessionAndStampSource_whenSessionFoundForExactDate() {
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);
            final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = buildPastSession(startDate);

            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(startDate), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(session));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            final List<BookedPastSession> responses =
                    service.moveHearingToPastDate(hearingId, courtCentreId, null, startDate, startDate, NINE_AM, NOON, MAGISTRATES, 30);

            assertEquals(1, responses.size());
            final BookedPastSession response = responses.get(0);
            assertEquals(hearingId, response.hearingId());
            assertEquals(session.getCourtScheduleId(), response.courtScheduleId());
            assertEquals(session.getCourtRoomId(), response.courtRoomId());
            assertEquals(MAY_FIRST, response.sessionDate());
            assertEquals(30, response.durationInMinutes());
            assertEquals(MOVE_TO_PAST_DATE_SOURCE, response.source());
            Assertions.assertFalse(response.overbooked());

            final AllocatedSlot bookedSlot = capturedBookedSlots().get(0);
            assertEquals(hearingId, bookedSlot.getHearingId());
            assertEquals(session.getCourtScheduleId(), bookedSlot.getCourtScheduleId());
            assertEquals(MOVE_TO_PAST_DATE_SOURCE, bookedSlot.getSource());
            assertEquals(30, bookedSlot.getDuration());
        }

        // The day's bookings, not court_schedule.available_duration_mins (no longer kept up to date
        // by bookings), say whether the moved hearing fits.
        @Test
        void shouldReportTheDayOverbooked_whenItsBookingsLeaveNoRoom_whateverTheCounterSays() {
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);
            final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = buildPastSession(startDate);
            session.setAvailableDuration(240);
            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(startDate), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(session));
            when(allocatedListingRepository.getAllocatedListingsByCourtScheduleId(List.of(session.getCourtScheduleId())))
                    .thenReturn(List.of(new uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedListingTotalBooked()
                            .courtScheduleId(session.getCourtScheduleId()).totalBooked(220)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            final BookedPastSession response = service.moveHearingToPastDate(
                    UUID.randomUUID().toString(), courtCentreId, null, startDate, startDate, NINE_AM, NOON, MAGISTRATES, 30).get(0);

            Assertions.assertTrue(response.overbooked());
        }

        @Test
        void shouldNotReportTheDayOverbooked_whenItsBookingsLeaveRoom_whateverTheCounterSays() {
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);
            final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = buildPastSession(startDate);
            session.setAvailableDuration(0);
            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(startDate), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(session));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            final BookedPastSession response = service.moveHearingToPastDate(
                    UUID.randomUUID().toString(), courtCentreId, null, startDate, startDate, NINE_AM, NOON, MAGISTRATES, 30).get(0);

            Assertions.assertFalse(response.overbooked());
        }

        @Test
        void shouldStampSubmittedStartAndEndTimeOnBookedSlot_notTheSessionWindow() {
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);
            // the session's own window is 09:00-17:00; the booked slot must reflect the SUBMITTED 10:30-12:45
            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(startDate), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(buildPastSession(startDate)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            final BookedPastSession response = service.moveHearingToPastDate(
                    hearingId, courtCentreId, null, startDate, startDate, "10:30", "12:45", MAGISTRATES, 20).get(0);

            assertEquals("2026-05-01T10:30:00.000Z", response.sessionStartTime());
            assertEquals("2026-05-01T12:45:00.000Z", response.sessionEndTime());
            assertEquals(20, response.durationInMinutes());
            // the persisted allocation also carries the submitted start time (not the session window)
            assertEquals("2026-05-01T10:30:00.000Z", capturedBookedSlots().get(0).getHearingStartTime());
        }

        @Test
        void shouldSearchWithTheSubmittedStartTimeOnTheRequestedDay() {
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);
            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(startDate), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(buildPastSession(startDate)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            service.moveHearingToPastDate(UUID.randomUUID().toString(), courtCentreId, null, startDate, startDate, "14:15", "15:00", MAGISTRATES, 45);

            verify(courtScheduleRepository).findSessionForMoveToPastDate(eq(courtCentreId), isNull(), eq(startDate),
                    eq(LocalDateTime.of(2026, 5, 1, 14, 15)), eq(MAGISTRATES));
        }

        @Test
        void shouldBookOnlyWorkingDaysAcrossAMultiDayRangeInOneAtomicCall() {
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate friday = LocalDate.of(2026, 7, 3);
            final LocalDate monday = LocalDate.of(2026, 7, 6);

            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(friday), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(buildPastSession(friday)));
            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(monday), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(buildPastSession(monday)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            final List<BookedPastSession> responses = service.moveHearingToPastDate(
                    UUID.randomUUID().toString(), courtCentreId, null, friday, monday, NINE_AM, NOON, MAGISTRATES, 30);

            // Fri + Mon only (Sat/Sun skipped), never queried, one atomic booking call with both slots
            assertEquals(2, responses.size());
            assertEquals("2026-07-03", responses.get(0).sessionDate());
            assertEquals("2026-07-06", responses.get(1).sessionDate());
            verify(courtScheduleRepository, org.mockito.Mockito.never())
                    .findSessionForMoveToPastDate(any(), any(), eq(LocalDate.of(2026, 7, 4)), any(), any());
            assertEquals(2, capturedBookedSlots().size());
        }

        @Test
        void shouldBookSaturday_whenWeekendOnlySpanRequested() {
            // magistrates remand courts sit Saturdays: a weekend-only span books the requested day
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate saturday = LocalDate.of(2026, 7, 25);
            final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = buildPastSession(saturday);

            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(saturday), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(session));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            final List<BookedPastSession> responses = service.moveHearingToPastDate(
                    UUID.randomUUID().toString(), courtCentreId, null, saturday, saturday, "10:30", "10:50", MAGISTRATES, 20);

            assertEquals(1, responses.size());
            assertEquals("2026-07-25", responses.get(0).sessionDate());
            assertEquals(session.getCourtScheduleId(), responses.get(0).courtScheduleId());
        }

        @Test
        void shouldBookBothWeekendDays_forASaturdayToSundaySpan() {
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate saturday = LocalDate.of(2026, 7, 25);
            final LocalDate sunday = LocalDate.of(2026, 7, 26);

            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(saturday), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(buildPastSession(saturday)));
            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(sunday), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(buildPastSession(sunday)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            final List<BookedPastSession> responses = service.moveHearingToPastDate(
                    UUID.randomUUID().toString(), courtCentreId, null, saturday, sunday, NINE_AM, NOON, MAGISTRATES, 30);

            assertEquals(2, responses.size());
            assertEquals("2026-07-25", responses.get(0).sessionDate());
            assertEquals("2026-07-26", responses.get(1).sessionDate());
        }

        @Test
        void shouldSupportCrownJurisdiction() {
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);

            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(startDate), any(), eq(CROWN)))
                    .thenReturn(Optional.of(buildPastSession(startDate)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            assertEquals(1, service.moveHearingToPastDate(
                    UUID.randomUUID().toString(), courtCentreId, null, startDate, startDate, NINE_AM, NOON, CROWN, 30).size());
        }

        /** SPRDT-1447 test finding: CROWN keeps the submitted start/end and books the window, like MAGISTRATES. */
        @Test
        void shouldStampSubmittedTimesAndWindowDuration_forCrown() {
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);
            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(startDate), any(), eq(CROWN)))
                    .thenReturn(Optional.of(buildPastSession(startDate)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            final BookedPastSession response = service.moveHearingToPastDate(
                    UUID.randomUUID().toString(), courtCentreId, null, startDate, startDate, "10:00", "11:00", CROWN, 60).get(0);

            assertEquals("2026-05-01T10:00:00.000Z", response.sessionStartTime());
            assertEquals("2026-05-01T11:00:00.000Z", response.sessionEndTime());
            assertEquals(60, response.durationInMinutes());
            final AllocatedSlot booked = capturedBookedSlots().get(0);
            assertEquals("2026-05-01T10:00:00.000Z", booked.getHearingStartTime());
            assertEquals(60, booked.getDuration());
        }

        @Test
        void shouldScopeSearchToTheRequestedRoom() {
            final String courtCentreId = UUID.randomUUID().toString();
            final String courtRoomId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);

            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), eq(courtRoomId), eq(startDate), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(buildPastSession(startDate)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            service.moveHearingToPastDate(UUID.randomUUID().toString(), courtCentreId, courtRoomId, startDate, startDate, NINE_AM, NOON, MAGISTRATES, 30);

            verify(courtScheduleRepository).findSessionForMoveToPastDate(eq(courtCentreId), eq(courtRoomId), eq(startDate), any(), eq(MAGISTRATES));
        }

        @Test
        void shouldReleasePriorAllocationBeforeBooking_whenTheHearingIsAlreadyAllocated() {
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);

            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(startDate), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(buildPastSession(startDate)));
            when(courtScheduleRepository.findAllocatedListingByHearingId(hearingId)).thenReturn(Optional.of(new AllocatedListing()));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            service.moveHearingToPastDate(hearingId, courtCentreId, null, startDate, startDate, NINE_AM, NOON, MAGISTRATES, 30);

            final org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(courtScheduleRepository);
            inOrder.verify(courtScheduleRepository).releaseOldAllocatedListings(hearingId);
            inOrder.verify(courtScheduleRepository).saveBookedSlots(any(), eq(false), eq(false));
        }

        @Test
        void shouldThrowNoSessionException_withoutReleasingOrBooking_whenNoSessionFoundForExactDate() {
            final String hearingId = UUID.randomUUID().toString();
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);

            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(startDate), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.empty());

            Assertions.assertThrows(MoveHearingToPastDateNoSessionException.class,
                    () -> service.moveHearingToPastDate(hearingId, courtCentreId, null, startDate, startDate, NINE_AM, NOON, MAGISTRATES, 30));

            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        @Test
        void shouldBookNoDayWhenAnyDayInRangeHasNoSession() {
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate day1 = LocalDate.of(2026, 7, 1);
            final LocalDate day2 = LocalDate.of(2026, 7, 2);

            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(day1), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(buildPastSession(day1)));
            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(day2), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.empty());

            Assertions.assertThrows(MoveHearingToPastDateNoSessionException.class,
                    () -> service.moveHearingToPastDate(UUID.randomUUID().toString(), courtCentreId, null, day1, day2, NINE_AM, NOON, MAGISTRATES, 30));

            // atomic - all sessions resolved before any booking, so nothing is booked when one day misses
            verify(courtScheduleRepository, org.mockito.Mockito.never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        @Test
        void shouldThrowNoSessionException_whenPersistFails() {
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate startDate = LocalDate.of(2026, 5, 1);

            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(startDate), any(), eq(MAGISTRATES)))
                    .thenReturn(Optional.of(buildPastSession(startDate)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false)))
                    .thenReturn(new Result().msg("could not persist").success(false));

            Assertions.assertThrows(MoveHearingToPastDateNoSessionException.class,
                    () -> service.moveHearingToPastDate(UUID.randomUUID().toString(), courtCentreId, null, startDate, startDate, NINE_AM, NOON, MAGISTRATES, 30));
        }

        // ─── Restored from the pre-SPRDT-1447b Crown move tests, now on the shared method (both jurisdictions) ───

        /** Restored: should_throwNoSession_when_noPastSessionAvailable - a single-day move without an endDate. */
        @ParameterizedTest
        @ValueSource(strings = {MAGISTRATES, CROWN})
        void shouldThrowNoSession_whenNoPastSessionAvailable_andNoEndDate(final String jurisdiction) {
            final LocalDate day = LocalDate.of(2025, 1, 10);

            Assertions.assertThrows(MoveHearingToPastDateNoSessionException.class,
                    () -> service.moveHearingToPastDate(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                            UUID.randomUUID().toString(), day, null, TEN_AM, ELEVEN_AM, jurisdiction, 60));

            verify(courtScheduleRepository, org.mockito.Mockito.never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        /** Restored: should_throwNoSession_when_endDateEqualsStartDateAndNoSessionAvailable - the invalid same-day move. */
        @ParameterizedTest
        @ValueSource(strings = {MAGISTRATES, CROWN})
        void shouldThrowNoSessionWithoutReleasing_whenSameDayMoveHasNoSession(final String jurisdiction) {
            final LocalDate day = LocalDate.of(2025, 1, 10);

            Assertions.assertThrows(MoveHearingToPastDateNoSessionException.class,
                    () -> service.moveHearingToPastDate(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                            UUID.randomUUID().toString(), day, day, TEN_AM, ELEVEN_AM, jurisdiction, 60));

            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        /** Restored: should_throwNoSession_when_genuineDateRangeFindsNothing - MAGISTRATES only (a CROWN range is rejected by the API). */
        @Test
        void shouldThrowNoSessionWithoutReleasing_whenMagistratesRangeFindsNothing() {
            Assertions.assertThrows(MoveHearingToPastDateNoSessionException.class,
                    () -> service.moveHearingToPastDate(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                            UUID.randomUUID().toString(), LocalDate.of(2025, 1, 10), LocalDate.of(2025, 1, 13),
                            TEN_AM, ELEVEN_AM, MAGISTRATES, 360));

            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        /** Restored: should_scopeSearchToRequestedRoom_when_courtRoomIdSupplied. */
        @ParameterizedTest
        @ValueSource(strings = {MAGISTRATES, CROWN})
        void shouldSearchOnlyTheRequestedRoom(final String jurisdiction) {
            final String courtCentreId = UUID.randomUUID().toString();
            final String courtRoomId = UUID.randomUUID().toString();
            final LocalDate day = LocalDate.of(2025, 3, 3);
            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), eq(courtRoomId), eq(day), any(), eq(jurisdiction)))
                    .thenReturn(Optional.of(buildPastSession(day)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            service.moveHearingToPastDate(UUID.randomUUID().toString(), courtCentreId, courtRoomId, day, day, TEN_AM, ELEVEN_AM, jurisdiction, 60);

            verify(courtScheduleRepository).findSessionForMoveToPastDate(eq(courtCentreId), eq(courtRoomId), eq(day), any(), eq(jurisdiction));
        }

        /** Restored: should_needExactlyOneDay_when_endDateEqualsStartDateRegardlessOfDuration. */
        @ParameterizedTest
        @ValueSource(strings = {MAGISTRATES, CROWN})
        void shouldBookExactlyOneDay_forASameDayMove_regardlessOfDuration(final String jurisdiction) {
            final String courtCentreId = UUID.randomUUID().toString();
            final LocalDate day = LocalDate.of(2025, 3, 3);
            when(courtScheduleRepository.findSessionForMoveToPastDate(eq(courtCentreId), any(), eq(day), any(), eq(jurisdiction)))
                    .thenReturn(Optional.of(buildPastSession(day)));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            final List<BookedPastSession> responses = service.moveHearingToPastDate(
                    UUID.randomUUID().toString(), courtCentreId, null, day, day, TEN_AM, ELEVEN_AM, jurisdiction, 1800);

            assertEquals(1, responses.size());
            assertEquals(1, capturedBookedSlots().size());
            verify(courtScheduleRepository, org.mockito.Mockito.times(1))
                    .findSessionForMoveToPastDate(any(), any(), any(), any(), any());
        }

        /** Restored: should_bookTheRequestedRoomDateAndTimeSession_when_crownSingleDayMoveHasNoAnchor. */
        @ParameterizedTest
        @ValueSource(strings = {MAGISTRATES, CROWN})
        void shouldBookTheSessionFoundForTheRequestedRoomDateAndStartTime(final String jurisdiction) {
            final String courtCentreId = UUID.randomUUID().toString();
            final String courtRoomId = UUID.randomUUID().toString();
            final LocalDate day = LocalDate.of(2025, 3, 3);
            final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = buildPastSession(day);
            when(courtScheduleRepository.findSessionForMoveToPastDate(courtCentreId, courtRoomId, day,
                    LocalDateTime.of(2025, 3, 3, 14, 0), jurisdiction)).thenReturn(Optional.of(session));
            when(courtScheduleRepository.saveBookedSlots(any(), eq(false), eq(false))).thenReturn(success());

            final List<BookedPastSession> responses = service.moveHearingToPastDate(
                    UUID.randomUUID().toString(), courtCentreId, courtRoomId, day, day, "14:00", "15:00", jurisdiction, 60);

            assertEquals(session.getCourtScheduleId(), responses.get(0).courtScheduleId());
            final AllocatedSlot booked = capturedBookedSlots().get(0);
            assertEquals(session.getCourtScheduleId(), booked.getCourtScheduleId());
            assertEquals(MOVE_TO_PAST_DATE_SOURCE, booked.getSource());
        }

        /** Restored: should_throwNoSessionWithoutFallbackOrRelease_when_requestedRoomHasNoSessionAtThatTime. */
        @ParameterizedTest
        @ValueSource(strings = {MAGISTRATES, CROWN})
        void shouldNotFallBackToAnotherRoomOrRelease_whenRequestedRoomHasNoSessionAtThatTime(final String jurisdiction) {
            final String courtCentreId = UUID.randomUUID().toString();
            final String courtRoomId = UUID.randomUUID().toString();
            final LocalDate day = LocalDate.of(2025, 3, 3);

            Assertions.assertThrows(MoveHearingToPastDateNoSessionException.class,
                    () -> service.moveHearingToPastDate(UUID.randomUUID().toString(), courtCentreId, courtRoomId,
                            day, day, TEN_AM, ELEVEN_AM, jurisdiction, 60));

            // exactly one lookup, scoped to the requested room and time - never a room-less (centre-wide) retry
            verify(courtScheduleRepository, org.mockito.Mockito.times(1)).findSessionForMoveToPastDate(
                    courtCentreId, courtRoomId, day, LocalDateTime.of(2025, 3, 3, 10, 0), jurisdiction);
            verify(courtScheduleRepository, org.mockito.Mockito.never()).findSessionForMoveToPastDate(any(), isNull(), any(), any(), any());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).releaseOldAllocatedListings(any());
            verify(courtScheduleRepository, org.mockito.Mockito.never()).saveBookedSlots(any(), anyBoolean(), anyBoolean());
        }

        private Result success() {
            return new Result().msg("").success(true);
        }

        @SuppressWarnings(UNCHECKED)
        private List<AllocatedSlot> capturedBookedSlots() {
            final org.mockito.ArgumentCaptor<List<AllocatedSlot>> captor = org.mockito.ArgumentCaptor.captor();
            verify(courtScheduleRepository).saveBookedSlots(captor.capture(), eq(false), eq(false));
            return captor.getValue();
        }

        private uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule buildPastSession(final LocalDate date) {
            final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = new uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule();
            session.setCourtScheduleId(UUID.randomUUID().toString());
            session.setOuCode("B01LY00");
            session.setCourtRoomId(UUID.randomUUID().toString());
            session.setCourtRoomNumber(1);
            session.setSessionDate(date);
            session.setSessionStartTime(date.atTime(9, 0).toInstant(java.time.ZoneOffset.UTC));
            session.setSessionEndTime(date.atTime(17, 0).toInstant(java.time.ZoneOffset.UTC));
            session.setIsDraft(false);
            session.setBusinessType("NGAP");
            session.setSlotBased(false);
            session.setMaxDuration(240);
            session.setAvailableDuration(240);
            return session;
        }
    }
}
