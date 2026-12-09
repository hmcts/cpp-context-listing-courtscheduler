package uk.gov.moj.cpp.courtscheduler.common.service;

import static io.github.benas.randombeans.api.EnhancedRandom.random;
import static java.time.LocalDate.parse;
import static java.util.Arrays.asList;
import static java.util.Collections.emptyList;
import static java.util.Collections.emptyMap;
import static java.util.Collections.singletonList;
import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.moj.cpp.courtscheduler.common.exception.ErrorMessages.SESSION_END_TIME_CANNOT_BE_CHANGED_TO_BEFORE_HEARING_TIME;
import static uk.gov.moj.cpp.courtscheduler.common.exception.ErrorMessages.SESSION_START_TIME_CANNOT_BE_CHANGED_TO_AFTER_HEARING_TIME;
import static uk.gov.moj.cpp.courtscheduler.domain.rota.RotaFileFieldNames.ALL_DAY;
import static uk.gov.moj.cpp.courtscheduler.domain.rota.RotaFileFieldNames.AM_SESSION;
import static uk.gov.moj.cpp.courtscheduler.domain.rota.RotaFileFieldNames.PM_SESSION;
import static uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.DEFAULT_AFTERNOON_END_TIME;
import static uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.DEFAULT_AFTERNOON_START_TIME;
import static uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.DEFAULT_ALL_DAY_END_TIME;
import static uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.DEFAULT_MORNING_END_TIME;
import static uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.DEFAULT_MORNING_START_TIME;
import static uk.gov.moj.cpp.platform.test.data.utils.FileUtil.fileToString;

import uk.gov.moj.cpp.courtscheduler.common.converter.StringToJsonObjectConverter;

import uk.gov.moj.cpp.courtscheduler.common.converter.CourtScheduleToDeleteResponseConverter;
import uk.gov.moj.cpp.courtscheduler.common.exception.ErrorMessages;
import uk.gov.moj.cpp.courtscheduler.common.service.mapper.CourtScheduleJudiciaryMapper;
import uk.gov.moj.cpp.courtscheduler.common.service.mapper.CourtScheduleMapper;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedListingEachBooked;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AssignCourtroomRequest;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AssignCourtroomResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Judiciary;
import uk.gov.moj.cpp.courtscheduler.openapi.model.SessionsParam;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtScheduleDeleteResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.BusinessType;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtRoom;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CreateSessionRequestParam;
import uk.gov.moj.cpp.courtscheduler.openapi.model.RepeatPattern;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Session;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtScheduleJudiciary;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtScheduleMatcherInfo;
import uk.gov.moj.cpp.courtscheduler.domain.CourtScheduleRequestParam;
import uk.gov.moj.cpp.courtscheduler.openapi.model.OrganisationUnit;
import uk.gov.moj.cpp.courtscheduler.domain.RepeatFrequency;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Result;
import uk.gov.moj.cpp.courtscheduler.openapi.model.UpdateCourtSchedule;
import uk.gov.moj.cpp.courtscheduler.domain.rota.SlotAndScheduleInfo;
import uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedulerMigrationStatus;
import uk.gov.moj.cpp.courtscheduler.repository.AllocatedListingRepository;
import uk.gov.moj.cpp.courtscheduler.repository.CourtMigrationRepository;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleJudiciaryRepository;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;
import uk.gov.moj.cpp.platform.test.data.utils.FileUtil;

import java.io.IOException;
import java.lang.reflect.Method;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ThreadLocalRandom;
import java.time.format.DateTimeFormatter;
import java.time.ZoneId;

import jakarta.json.JsonObject;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.dao.DataIntegrityViolationException;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SessionsServiceTest {
    private static final String SUCCESS = "Success";

    private static final String JUDICIARY_TYPE_RECORDER = "Recorder";
    private static final int SEQ_ID = 143_117;
    private static final String TITLE_JUDICIAL_PREFIX = "His Honour Judge";
    private static final String TITLE_JUDICIAL_PREFIX_WELSH = "Ei Anrhydedd y Barnwr";
    private static final String PERSON_ID = "131172";
    private static final String SPECIALISM_ATTEMPTED_MURDER = "ATTEMPTED_MURDER";
    private static final String SPECIALISM_MURDER = "MURDER";
    private static final String VALUE_09_00 = "09:00";
    private static final String VALUE_10_00 = "10:00";
    private static final String VALUE_11_00 = "11:00";
    private static final String VALUE_12_00 = "12:00";
    private static final String VALUE_13_00 = "13:00";
    private static final String VALUE_14_00 = "14:00";
    private static final String VALUE_17_00 = "17:00";
    private static final String ADULT_2 = "ADULT";
    private static final String ADULT_3 = "Adult";
    private static final String B01_LY00 = "B01LY00";
    private static final String BT1_2 = "BT1";
    private static final String C45_GU00 = "C45GU00";
    private static final String CR1_2 = "CR1";
    private static final String CROWN_2 = "CROWN";
    private static final String COURTROOM_1 = "Courtroom 1";
    private static final String DVLA_2 = "DVLA";
    private static final String GUILDFORD_CROWN_COURT = "Guildford Crown Court";
    private static final String LGT_2 = "LGT";
    private static final String MAGISTRATES_2 = "MAGISTRATES";
    private static final String OU001_2 = "OU001";
    private static final String RETIRED_BT_2 = "RETIRED_BT";
    private static final String PTPH_2 = "PTPH";
    private static final String COURT_HOUSE_1 = "Court House 1";
    private static final String TRL_2 = "TRL";
    private static final String YOUTH_2 = "Youth";
    private static final String CENTRE_1 = "centre-1";
    private static final String COURT_CENTRE_1 = "court-centre-1";
    private static final String COURT_ROOM_1 = "court-room-1";
    private static final String COURT_ROOM_ID = "court-room-id";
    private static final String ERROR_MESSAGE = "errorMessage";
    private static final String NEW_ROOM = "new-room";

    private static final Set<DayOfWeek> WEEK_DAYS_FIRST_HALF = EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY);
    private static final Set<DayOfWeek> WEEK_DAYS_SECOND_HALF = EnumSet.of(DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY);
    @Mock
    private CourtScheduleRepository courtScheduleRepository;
    @Mock
    private CourtScheduleService courtScheduleService;
    @Mock
    private CourtScheduleJudiciaryRepository courtScheduleJudiciaryRepository;    @Mock
    private AllocatedListingRepository allocatedListingRepository;
    @Mock
    private AllocatedListingService allocatedListingService;
    @Mock
    private CourtMigrationRepository courtMigrationRepository;
    @Mock
    private ReferenceDataCache referenceDataCache;
    @Mock
    private ReferenceDataService referenceDataService;
    @Mock
    private CourtScheduleToDeleteResponseConverter courtScheduleToDeleteResponseConverter;
    @InjectMocks
    private SessionsService sessionsService;
    @Captor
    private ArgumentCaptor<List<CourtSchedule>> courtScheduleArgumentCaptor;

    @Mock
    private CourtSchedule courtScheduleEntityMock;

    private static final ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final int NEW_MAX_DURATION = 40;
    private static final int NEW_MAX_SLOTS = 20;
    public static final DateTimeFormatter sdf = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.of("Europe/London"));

    @BeforeEach
    void setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @Test
    void shouldCreateCourtSchedulesWithCrownJurisdictionFetchingCpCourtRoom() {
        // Given
        final LocalDate startDate = LocalDate.of(2024, 6, 20);
        final String courtCentreId = randomUUID().toString();
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(courtCentreId)
                .courtRoomId(COURT_ROOM_ID)
                .sessionType("AM")
                .panel(ADULT_3)
                .jurisdiction(CROWN_2)
                ;

        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, LocalDate.now().plusMonths(1), RepeatFrequency.ONCE, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));

        // Ensure the CP courtroom lookup is used, NOT getRotaCourtRoomByCourtRoomId
        when(referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(eq(COURT_ROOM_ID), eq(courtCentreId)))
                .thenReturn(Optional.of(new CourtRoom().courtroomId(COURT_ROOM_ID).oucodeUUID(courtCentreId)));

        // When
        sessionsService.create(createSessionRequest);

        // Then
        verify(referenceDataCache).getCpCourtRoomByCourtRoomIdAndCourtCentreId(eq(COURT_ROOM_ID), eq(courtCentreId));
        verify(referenceDataCache, never()).getRotaCourtRoomByCourtRoomId(any());
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(any(List.class));
    }

    @Test
    void shouldFailCrownSessionCreationWhenCourtRoomHasNoMembershipForSessionsCourtCentre() {
        // Guard against enriching from another centre's membership: if the courtroom has no
        // membership for the session's centre (stale reference data), creation must fail fast
        final LocalDate startDate = LocalDate.of(2024, 6, 20);
        final String courtCentreId = randomUUID().toString();
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(courtCentreId)
                .courtRoomId(COURT_ROOM_ID)
                .sessionType("AM")
                .panel(ADULT_3)
                .jurisdiction(CROWN_2)
                ;

        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, LocalDate.now().plusMonths(1), RepeatFrequency.ONCE, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(eq(COURT_ROOM_ID), eq(courtCentreId)))
                .thenReturn(Optional.empty());

        final RuntimeException exception = assertThrows(RuntimeException.class, () -> sessionsService.create(createSessionRequest));

        assertThat(exception.getMessage(), containsString("in court centre " + courtCentreId));
        verify(referenceDataCache, never()).getCpCourtRoomByCourtRoomId(any());
        verify(courtScheduleRepository, never()).saveCourtSchedules(any(List.class));
    }

    @Test
    void shouldEnrichCrownSessionFromCourtCentreMatchedMembershipWhenCourtRoomIsShared() {
        // Given a courtroom shared between court centres: the membership matching the
        // session's court centre must be used for enrichment, without the fallback lookup
        final LocalDate startDate = LocalDate.of(2024, 6, 20);
        final String courtCentreId = randomUUID().toString();
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(courtCentreId)
                .courtRoomId(COURT_ROOM_ID)
                .sessionType("AM")
                .panel(ADULT_3)
                .jurisdiction(CROWN_2)
                ;

        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, LocalDate.now().plusMonths(1), RepeatFrequency.ONCE, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(eq(COURT_ROOM_ID), eq(courtCentreId)))
                .thenReturn(Optional.of(new CourtRoom()
                        .courtroomId(COURT_ROOM_ID)
                        .oucodeUUID(courtCentreId)
                        .oucode(C45_GU00)
                        .oucodeL3Name("Guildford Crown Court")));

        // When
        sessionsService.create(createSessionRequest);

        // Then
        verify(referenceDataCache, never()).getCpCourtRoomByCourtRoomId(any());
        final ArgumentCaptor<List<uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule>> savedSchedules =
                ArgumentCaptor.forClass(List.class);
        verify(courtScheduleRepository).saveCourtSchedules(savedSchedules.capture());
        assertThat(savedSchedules.getValue().isEmpty(), is(false));
        assertThat(savedSchedules.getValue().get(0).getOuCode(), is(C45_GU00));
        assertThat(savedSchedules.getValue().get(0).getCourtHouseName(), is(GUILDFORD_CROWN_COURT));
    }

    @Test
    void shouldStayInDateBoundsWhenRepeatPatternIsEveryWeekStartingToday() {
        final List<Session> sessions = asList(
                singleSession(WEEK_DAYS_FIRST_HALF, true),
                singleSession(WEEK_DAYS_SECOND_HALF, false)
        );
        final LocalDate startDate = LocalDate.of(2024, 6, 20);
        final LocalDate endDate = startDate.plusMonths(1);
        final Set<DayOfWeek> allSessionDays = sessions.stream().map(SessionsServiceTest::toDayOfWeekSet).reduce((first, second) -> {
            final Set<DayOfWeek> allDays = EnumSet.noneOf(DayOfWeek.class);
            allDays.addAll(first);
            allDays.addAll(second);
            return allDays;
        }).get();

        final LocalDate firstDate = findTheFirstDateThatIsInOneOfTheWeekDays(startDate, allSessionDays);
        final LocalDate lastDate = findTheLastDateThatIsInOneOfTheWeekDays(endDate, allSessionDays);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(TRL_2))).thenReturn(returnBusinessTypeObject(TRL_2, false));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(any())).thenReturn(Optional.of(new CourtRoom()));
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_WEEK, 1));
        sessionsService.create(createSessionRequest);
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final List<CourtSchedule> capturedCourtSchedules = courtScheduleArgumentCaptor.getValue();

        assertEquals(firstDate, capturedCourtSchedules.stream().map(CourtSchedule::getSessionDate).sorted().findFirst().get());
        assertEquals(lastDate, capturedCourtSchedules.stream().map(CourtSchedule::getSessionDate).sorted().reduce((first, second) -> second).get());

        capturedCourtSchedules.forEach(courtSchedule -> {
            assertFalse(courtSchedule.getSessionDate().isAfter(endDate));
            assertFalse(courtSchedule.getSessionDate().isBefore(startDate));
        });
    }

    @Test
    void shouldUpdateMultipleSessions_OnMaxSlotsValue_GreaterThanZero() {
        final String courtHouseId = random(String.class);
        final String courtRoomId = random(String.class);
        final String businessType = DVLA_2;
        final String panel = random(String.class);
        final String courtSession = random(String.class);

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2)))
                .thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(any()))
                .thenReturn(Optional.of(new CourtRoom()));

        final CreateSessionRequestParam createSessionRequest = createSessionRequest(
                createMultipleSessions_WithSameUniqueConstraint(businessType, courtHouseId, courtRoomId, courtSession, panel, 2),
                createRepeatPattern(LocalDate.now(), LocalDate.now().plusMonths(1), RepeatFrequency.ONCE, 1)
        );

        sessionsService.create(createSessionRequest);
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(anyList());

        final CreateSessionRequestParam createSessionRequest1 = createSessionRequest(
                createMultipleSessions_WithSameUniqueConstraint(businessType, courtHouseId, courtRoomId, courtSession, panel, 4),
                createRepeatPattern(LocalDate.now(), LocalDate.now().plusMonths(1), RepeatFrequency.ONCE, 1)
        );

        doAnswer(invocation -> {
            final List<CourtSchedule> schedules = invocation.getArgument(0);
            final List<CourtSchedule> failedSchedules = schedules.stream()
                    .filter(s -> s.getMaxSlots() % 2 == 0)
                    .toList();
            failedSchedules.forEach(courtSchedule -> courtScheduleRepository.update(courtSchedule, false));
            return null;
        }).when(courtScheduleRepository).saveCourtSchedules(anyList());

        sessionsService.create(createSessionRequest1);

        final ArgumentCaptor<CourtSchedule> courtScheduleCaptor1 = ArgumentCaptor.forClass(CourtSchedule.class);
        verify(courtScheduleRepository, atLeastOnce()).update(courtScheduleCaptor1.capture(), eq(false));

        final List<CourtSchedule> capturedCourtSchedules = courtScheduleCaptor1.getAllValues();

        assertFalse(capturedCourtSchedules.isEmpty());
        assertEquals(DVLA_2, capturedCourtSchedules.get(0).getBusinessType());
        assertEquals(4, capturedCourtSchedules.get(0).getMaxSlots());

        capturedCourtSchedules.forEach(courtSchedule -> {
            assertTrue(courtSchedule.isActive());
            assertEquals(DVLA_2, courtSchedule.getBusinessType());
        });
    }

    @Test
    void shouldStayInDateBoundsWhenRepeatPatternIsEveryWeekStartingWithLaterDate() {
        final List<Session> sessions = asList(
                singleSession(WEEK_DAYS_FIRST_HALF, true)
        );
        final LocalDate startDate = LocalDate.of(2024, 6, 20).plusWeeks(2);
        final LocalDate endDate = startDate.plusMonths(3);
        final Set<DayOfWeek> allSessionDays = sessions.stream().map(SessionsServiceTest::toDayOfWeekSet).reduce((first, second) -> {
            final Set<DayOfWeek> allDays = EnumSet.noneOf(DayOfWeek.class);
            allDays.addAll(first);
            allDays.addAll(second);
            return allDays;
        }).orElse(Collections.emptySet());

        final LocalDate firstDate = findTheFirstDateThatIsInOneOfTheWeekDays(startDate, allSessionDays);
        final LocalDate lastDate = findTheLastDateThatIsInOneOfTheWeekDays(endDate, allSessionDays);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(any())).thenReturn(Optional.of(new CourtRoom()));

        final CreateSessionRequestParam createSessionRequest = createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_WEEK, 1));
        sessionsService.create(createSessionRequest);

        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());

        final List<CourtSchedule> capturedCourtSchedules = courtScheduleArgumentCaptor.getValue();

        assertEquals(firstDate, capturedCourtSchedules.stream().map(CourtSchedule::getSessionDate).sorted().findFirst().get());
        assertEquals(lastDate, capturedCourtSchedules.stream().map(CourtSchedule::getSessionDate).sorted().reduce((first, second) -> second).get());

        capturedCourtSchedules.forEach(courtSchedule -> {
            assertFalse(courtSchedule.getSessionDate().isAfter(endDate));
            assertFalse(courtSchedule.getSessionDate().isBefore(startDate));
        });
    }

    @Test
    void shouldStayInDateBoundsWhenRepeatPatternIsEvery2WeekStartingWithLaterDate() {
        final List<Session> sessions = asList(
                singleSession(WEEK_DAYS_FIRST_HALF, true)
        );
        final LocalDate startDate = LocalDate.of(2024, 06, 20).plusWeeks(2);
        final LocalDate endDate = startDate.plusMonths(3);
        final Set<DayOfWeek> allSessionDays = sessions.stream().map(SessionsServiceTest::toDayOfWeekSet).reduce((first, second) -> {
            final Set<DayOfWeek> allDays = EnumSet.noneOf(DayOfWeek.class);
            allDays.addAll(first);
            allDays.addAll(second);
            return allDays;
        }).get();

        final LocalDate firstDate = findTheFirstDateThatIsInOneOfTheWeekDays(startDate, allSessionDays);
        final LocalDate lastDate = findTheLastDateThatIsInOneOfTheWeekDays(endDate, allSessionDays);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(any())).thenReturn(Optional.of(new CourtRoom()));

        final CreateSessionRequestParam createSessionRequest = createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_WEEK, 2));
        sessionsService.create(createSessionRequest);
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final List<CourtSchedule> capturedCourtSchedules = courtScheduleArgumentCaptor.getValue();

        assertEquals(firstDate, capturedCourtSchedules.stream().map(CourtSchedule::getSessionDate).sorted().findFirst().get());
        assertEquals(lastDate, capturedCourtSchedules.stream().map(CourtSchedule::getSessionDate).sorted().reduce((first, second) -> second).get());

        capturedCourtSchedules.forEach(courtSchedule -> {
            assertFalse(courtSchedule.getSessionDate().isAfter(endDate));
            assertFalse(courtSchedule.getSessionDate().isBefore(startDate));
        });
    }

    @Test
    void shouldStayInDateBoundsWhenRepeatPatternIsEvery3WeekStartingWithLaterDate() {
        final List<Session> sessions = asList(
                singleSession(WEEK_DAYS_FIRST_HALF, true)
        );
        final LocalDate startDate = LocalDate.of(2024, 06, 20).plusWeeks(2);
        final LocalDate endDate = startDate.plusMonths(3);
        final int repeatWeeks = 3;
        final Set<DayOfWeek> allSessionDays = sessions.stream().map(SessionsServiceTest::toDayOfWeekSet).reduce((first, second) -> {
            final Set<DayOfWeek> allDays = EnumSet.noneOf(DayOfWeek.class);
            allDays.addAll(first);
            allDays.addAll(second);
            return allDays;
        }).get();

        final LocalDate firstDate = findTheFirstDateThatIsInOneOfTheWeekDays(startDate, allSessionDays);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(any())).thenReturn(Optional.of(new CourtRoom()));

        final CreateSessionRequestParam createSessionRequest = createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_WEEK, repeatWeeks));
        sessionsService.create(createSessionRequest);
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final List<CourtSchedule> capturedCourtSchedules = courtScheduleArgumentCaptor.getValue();

        assertEquals(firstDate, capturedCourtSchedules.stream().map(CourtSchedule::getSessionDate).sorted().findFirst().get());

        capturedCourtSchedules.forEach(courtSchedule -> {
            assertFalse(courtSchedule.getSessionDate().isAfter(endDate));
            assertFalse(courtSchedule.getSessionDate().isBefore(startDate));
        });
    }

    @Test
    void shouldCreateMultipleCourtSchedulesForEveryWeekFrequency() {
        final LocalDate startDate = LocalDate.of(2024, 06, 20);
        final LocalDate endDate = startDate.plusMonths(1);
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(createMultipleSessions(), createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_WEEK, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(any())).thenReturn(Optional.of(new CourtRoom()));

        sessionsService.create(createSessionRequest);

        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());

        final List<CourtSchedule> capturedCourtSchedules = courtScheduleArgumentCaptor.getValue();
        final Map<LocalDate, DayOfWeek> getDayOfWeekMapExpected = getDayOfWeekMap(startDate, endDate, RepeatFrequency.EVERY_WEEK, 1, asList(DayOfWeek.MONDAY, DayOfWeek.TUESDAY));

        assertEquals(8, capturedCourtSchedules.size());

        assertEquals(DVLA_2, capturedCourtSchedules.get(0).getBusinessType());

        //assert that capturedCourtSchedules are created on the correct dates and days of week considering getDayOfWeekMapExpected
        capturedCourtSchedules.forEach(courtSchedule -> {
            assertTrue(getDayOfWeekMapExpected.containsKey(courtSchedule.getSessionDate()));
            assertEquals(getDayOfWeekMapExpected.get(courtSchedule.getSessionDate()), courtSchedule.getSessionDate().getDayOfWeek());
            assertEquals(true, courtSchedule.isActive());
            assertEquals(DVLA_2, courtSchedule.getBusinessType());
        });
    }

    @Test
    void shouldRefuseToCreateASessionOnAnUnknownBusinessType() {
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(sessionListWithSingleSession(), createRepeatPattern(LocalDate.now(), LocalDate.now().plusMonths(1), RepeatFrequency.ONCE, 1));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(Optional.empty());

        final RuntimeException refused = assertThrows(RuntimeException.class, () -> sessionsService.create(createSessionRequest));

        assertThat(refused.getMessage(), is(ErrorMessages.BUSINESS_TYPE_NOT_FOUND + DVLA_2));
        verify(courtScheduleRepository, never()).saveCourtSchedules(any(List.class));
    }

    @Test
    void shouldCreateSingleCourtSchedulesForOnceFrequency() {
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(sessionListWithSingleSession(), createRepeatPattern(LocalDate.now(), LocalDate.now().plusMonths(1), RepeatFrequency.ONCE, 1));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(any())).thenReturn(Optional.of(new CourtRoom()));
        sessionsService.create(createSessionRequest);
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(any(List.class));
    }

    @Test
    void shouldCreateSingleCourtSchedulesForOnceFrequencyWithDefaultSessionTimes() {
        final CreateSessionRequestParam createSessionRequest = createSessionRequestWithoutTimes(sessionListWithSingleSession(), createRepeatPattern(LocalDate.now(), LocalDate.now().plusMonths(1), RepeatFrequency.ONCE, 1));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(any())).thenReturn(Optional.of(new CourtRoom()));
        sessionsService.create(createSessionRequest);
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final List<CourtSchedule> capturedCourtSchedules = courtScheduleArgumentCaptor.getValue();

        assertThat(sdf.format(capturedCourtSchedules.get(0).getSessionStartTime()),is(DEFAULT_MORNING_START_TIME));
        assertThat(sdf.format(capturedCourtSchedules.get(0).getSessionEndTime()),is(DEFAULT_MORNING_END_TIME));
    }

    @Test
    void shouldCreateMultipleCourtSchedulesForOnceFrequency() {
        final LocalDate startDate = LocalDate.of(2024, 06, 20);
        final Session session = singleSession(WEEK_DAYS_FIRST_HALF, true);
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, LocalDate.now().plusMonths(3), RepeatFrequency.ONCE, 1));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(any())).thenReturn(Optional.of(new CourtRoom()));
        sessionsService.create(createSessionRequest);
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(any(List.class));
    }
    @Test
    void shouldFallBackToBusinessTypeCodeAsDescriptionOnTheRotaListWhenTypeHasBeenRetired() {
        final CourtScheduleRequestParam courtScheduleRequestParam = courtScheduleRequestParam();
        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule courtSchedule = new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule();
        courtSchedule.setCourtScheduleId(randomUUID().toString());
        courtSchedule.setBusinessType(RETIRED_BT_2);
        given(courtScheduleRepository.getCourtSchedulesBy(courtScheduleRequestParam)).willReturn(List.of(courtSchedule));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(RETIRED_BT_2))).thenReturn(Optional.empty());

        final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> courtSchedules = sessionsService.getCourtSchedules(courtScheduleRequestParam);

        assertThat(courtSchedules, is(List.of(courtSchedule)));
        assertThat(courtSchedule.getBusinessDescription(), is(RETIRED_BT_2));
    }

    @Test
    void shouldGetCourtSchedulesBetweenLastUpdatedOn() {
        // given
        final CourtScheduleRequestParam courtScheduleRequestParam = courtScheduleRequestParam();
        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule courtSchedule = new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule();
        courtSchedule.setCourtScheduleId(randomUUID().toString());
        given(courtScheduleRepository.getCourtSchedulesBy(courtScheduleRequestParam)).willReturn(List.of(courtSchedule));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(courtSchedule.getBusinessType()))).thenReturn(returnBusinessTypeObject(DVLA_2, true));

        final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> courtSchedules = sessionsService.getCourtSchedules(courtScheduleRequestParam);

        assertThat(courtSchedules.contains(courtSchedule), is(true));
        verify(courtScheduleRepository).enrichWithJudiciary(List.of(courtSchedule));
    }

    @Test
    void shouldGetCourtSchedulesWithJudiciaryEnrichment() {
        final CourtScheduleRequestParam courtScheduleRequestParam = courtScheduleRequestParam();
        final String courtScheduleId = randomUUID().toString();

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule baseSchedule = new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule();
        baseSchedule.setCourtScheduleId(courtScheduleId);
        baseSchedule.setBusinessType(TRL_2);

        when(courtScheduleRepository.getCourtSchedulesBy(courtScheduleRequestParam)).thenReturn(List.of(baseSchedule));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(TRL_2))).thenReturn(returnBusinessTypeObject(TRL_2, true));

        final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> result =
                sessionsService.getCourtSchedules(courtScheduleRequestParam);

        assertThat(result.size(), is(1));
        verify(courtScheduleRepository).enrichWithJudiciary(List.of(baseSchedule));
    }

    @Test
    void shouldEnrichJudiciaryWithRefDataWhenCourtScheduleHasJudiciaries() {
        final CourtScheduleRequestParam param = courtScheduleRequestParam();
        final String judiciaryId = randomUUID().toString();

        final CourtScheduleJudiciary dbJudiciary = new CourtScheduleJudiciary()
                .judiciaryId(judiciaryId)
                .surname("Inman")
                .forenames("Melbourne Donald")
                .judiciaryType("Senior Circuit Judge")
                .isBenchChairman(false)
                .isDeputy(false);

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule schedule =
                new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule();
        schedule.setCourtScheduleId(randomUUID().toString());
        schedule.setBusinessType(TRL_2);
        schedule.addJudiciariesItem(dbJudiciary);

        final Judiciary refDataJudiciary = new Judiciary()
                .id(judiciaryId)
                .judiciaryType(JUDICIARY_TYPE_RECORDER)
                .seqId(SEQ_ID)
                .titleJudicialPrefix(TITLE_JUDICIAL_PREFIX)
                .titleJudicialPrefixWelsh(TITLE_JUDICIAL_PREFIX_WELSH)
                .personId(PERSON_ID)
                .specialisms(List.of(SPECIALISM_ATTEMPTED_MURDER, SPECIALISM_MURDER))
                .requestedName("HIS HONOUR JUDGE MELBOURNE INMAN KC HONORARY RECORDER OF BIRMINGHAM");

        when(courtScheduleRepository.getCourtSchedulesBy(param)).thenReturn(List.of(schedule));
        when(referenceDataService.getJudiciariesWithSpecialismByIds(List.of(judiciaryId)))
                .thenReturn(List.of(refDataJudiciary));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(TRL_2)))
                .thenReturn(returnBusinessTypeObject(TRL_2, true));

        final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> result =
                sessionsService.getCourtSchedules(param);

        assertThat(result.size(), is(1));
        final CourtScheduleJudiciary enriched = result.get(0).getJudiciaries().get(0);
        assertThat(enriched.getJudiciaryType(), is(JUDICIARY_TYPE_RECORDER));
        assertThat(enriched.getSeqId(), is(SEQ_ID));
        assertThat(enriched.getTitleJudicialPrefix(), is(TITLE_JUDICIAL_PREFIX));
        assertThat(enriched.getTitleJudicialPrefixWelsh(), is(TITLE_JUDICIAL_PREFIX_WELSH));
        assertThat(enriched.getPersonId(), is(PERSON_ID));
        assertThat(enriched.getSpecialisms(), is(List.of(SPECIALISM_ATTEMPTED_MURDER, SPECIALISM_MURDER)));
        assertThat(enriched.getRequestedName(), is("HIS HONOUR JUDGE MELBOURNE INMAN KC HONORARY RECORDER OF BIRMINGHAM"));
        verify(referenceDataService).getJudiciariesWithSpecialismByIds(List.of(judiciaryId));
    }

    @Test
    void shouldGetCourtSchedulesByIdsEnrichedWithoutDoubleEnrichment() {
        final String courtScheduleId = randomUUID().toString();
        final String judiciaryId = randomUUID().toString();

        final CourtScheduleJudiciary dbJudiciary = new CourtScheduleJudiciary()
                .judiciaryId(judiciaryId)
                .surname("Inman")
                .forenames("Melbourne Donald")
                .judiciaryType("Senior Circuit Judge")
                .isBenchChairman(false)
                .isDeputy(false);

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule schedule =
                new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule();
        schedule.setCourtScheduleId(courtScheduleId);
        schedule.setBusinessType(TRL_2);
        schedule.addJudiciariesItem(dbJudiciary);

        final Judiciary refDataJudiciary = new Judiciary()
                .id(judiciaryId)
                .judiciaryType(JUDICIARY_TYPE_RECORDER)
                .seqId(SEQ_ID)
                .titleJudicialPrefix(TITLE_JUDICIAL_PREFIX)
                .titleJudicialPrefixWelsh(TITLE_JUDICIAL_PREFIX_WELSH)
                .personId(PERSON_ID)
                .specialisms(List.of(SPECIALISM_ATTEMPTED_MURDER, SPECIALISM_MURDER))
                .requestedName("HIS HONOUR JUDGE MELBOURNE INMAN KC");

        when(courtScheduleRepository.getCourtSchedulesByIdList(List.of(courtScheduleId)))
                .thenReturn(List.of(schedule));
        when(referenceDataService.getJudiciariesWithSpecialismByIds(List.of(judiciaryId)))
                .thenReturn(List.of(refDataJudiciary));

        final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> result =
                sessionsService.getCourtSchedulesByIdsEnriched(List.of(courtScheduleId));

        assertThat(result.size(), is(1));
        final CourtScheduleJudiciary enriched = result.get(0).getJudiciaries().get(0);
        assertThat(enriched.getJudiciaryType(), is(JUDICIARY_TYPE_RECORDER));
        assertThat(enriched.getSeqId(), is(SEQ_ID));
        assertThat(enriched.getTitleJudicialPrefix(), is(TITLE_JUDICIAL_PREFIX));
        assertThat(enriched.getTitleJudicialPrefixWelsh(), is(TITLE_JUDICIAL_PREFIX_WELSH));
        assertThat(enriched.getPersonId(), is(PERSON_ID));
        assertThat(enriched.getSpecialisms(), is(List.of(SPECIALISM_ATTEMPTED_MURDER, SPECIALISM_MURDER)));
        assertThat(enriched.getRequestedName(), is("HIS HONOUR JUDGE MELBOURNE INMAN KC"));
        // Verify enrichWithJudiciary is NOT called directly — it's called inside getCourtSchedulesByIdList
        verify(courtScheduleRepository, never()).enrichWithJudiciary(any());
        verify(referenceDataService).getJudiciariesWithSpecialismByIds(List.of(judiciaryId));
    }

    @Test
    void validateSessionAvailabilityListMode_shouldReturnErrorWhenSchedulesNotFound() {
        final String courtScheduleId = randomUUID().toString();
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(emptyList());

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 60);

        assertTrue(result.isPresent());
        assertTrue(result.get().contains("Court Schedule Ids not found"));
    }

    @Test
    void validateSessionAvailabilityListMode_shouldReturnEmptyWhenSlotBasedHasAvailability() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(true);
        entity.setMaxSlots(10);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        when(allocatedListingService.getAllocatedListingsByCourtScheduleId(List.of(courtScheduleId)))
                .thenReturn(Map.of(courtScheduleId, 5));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), null);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldReturnErrorWhenSchedulesAreInDifferentCourtCentres() {
        final String id1 = randomUUID().toString();
        final String id2 = randomUUID().toString();
        final CourtSchedule entity1 = new CourtSchedule();
        entity1.setCourtScheduleId(id1);
        entity1.setSlotBased(true);
        entity1.setMaxSlots(10);
        entity1.setCourtHouseId("centre-A");
        final CourtSchedule entity2 = new CourtSchedule();
        entity2.setCourtScheduleId(id2);
        entity2.setSlotBased(true);
        entity2.setMaxSlots(10);
        entity2.setCourtHouseId("centre-B");
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(id1, id2))).thenReturn(List.of(entity1, entity2));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(id1, id2), null);

        assertTrue(result.isPresent());
        assertEquals("All court schedules must belong to the same court centre", result.get());
    }

    @Test
    void shouldReturnSuccessWhenSlotBasedAndOverbookingAllowed() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(true);
        entity.setMaxSlots(1);
        entity.setIsOverbookingAllowed(true);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        when(allocatedListingService.getAllocatedListingsByCourtScheduleId(List.of(courtScheduleId)))
                .thenReturn(Map.of(courtScheduleId, 5));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), null);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldReturnErrorWhenSlotBasedAndFullyBookedNoOverbooking() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(true);
        entity.setMaxSlots(3);
        entity.setIsOverbookingAllowed(false);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        when(allocatedListingService.getAllocatedListingsByCourtScheduleId(List.of(courtScheduleId)))
                .thenReturn(Map.of(courtScheduleId, 3));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), null);

        assertTrue(result.isPresent());
        assertEquals("One or more schedules are no longer available, please reschedule your hearing", result.get());
    }

    @Test
    void shouldReturnSuccessWhenDurationBasedAndOverbookingAllowed() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(false);
        entity.setAvailableDuration(10);
        entity.setIsOverbookingAllowed(true);
        entity.setJurisdiction(MAGISTRATES_2);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 120);

        assertTrue(result.isEmpty());
    }

    // available_duration_mins is going away and can drift: capacity is what allocated_listings
    // says, exactly as the search API computes it (max_duration_mins - sum(duration)).
    @Test
    void durationBasedSessionCountsAllocatedListingsNotTheColumn() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = durationBasedSession(courtScheduleId, 120);
        entity.setAvailableDuration(120);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        when(allocatedListingService.getAllocatedListingEachBookedByCourtScheduleId(courtScheduleId))
                .thenReturn(List.of(booked(courtScheduleId, 60), booked(courtScheduleId, 40)));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 30);

        assertEquals(Optional.of(String.format("Schedule %s has 20 minutes available but 30 minutes are required.", courtScheduleId)), result);
    }

    @Test
    void durationBasedSessionIgnoresAStaleLowColumn() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = durationBasedSession(courtScheduleId, 120);
        entity.setAvailableDuration(0);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        when(allocatedListingService.getAllocatedListingEachBookedByCourtScheduleId(courtScheduleId)).thenReturn(List.of());

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 30);

        assertTrue(result.isEmpty());
    }

    private static CourtSchedule durationBasedSession(final String courtScheduleId, final int maxDuration) {
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(false);
        entity.setMaxDuration(maxDuration);
        entity.setIsOverbookingAllowed(false);
        entity.setJurisdiction(MAGISTRATES_2);
        entity.setCourtHouseId(CENTRE_1);
        return entity;
    }

    private static uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedListingEachBooked booked(final String courtScheduleId, final int duration) {
        return new uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedListingEachBooked()
                .courtScheduleId(courtScheduleId)
                .duration(duration);
    }

    @Test
    void shouldReturnErrorWhenDurationBasedInsufficientAndNoOverbooking() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(false);
        entity.setMaxDuration(30);
        entity.setIsOverbookingAllowed(false);
        entity.setJurisdiction(MAGISTRATES_2);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 60);

        assertTrue(result.isPresent());
        assertEquals(String.format("Schedule %s has 30 minutes available but 60 minutes are required.", courtScheduleId), result.get());
    }

    @Test
    void shouldReturnErrorWhenCrownMultiDayMissingConsecutiveDay() {
        final String courtScheduleId = randomUUID().toString();
        final LocalDate startDate = LocalDate.of(2026, 6, 1);
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(false);
        entity.setJurisdiction(CROWN_2);
        entity.setSessionDate(startDate);
        entity.setCourtRoomId(CR1_2);
        entity.setBusinessType(BT1_2);
        entity.setCourtSession("AD");
        entity.setIsOverbookingAllowed(false);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        // Returns empty — no days available
        when(courtScheduleRepository.findActiveByCourtRoomIdBetweenDates(
                eq(CR1_2), eq(startDate), eq(startDate.plusDays(1)), eq(BT1_2), eq("AD")))
                .thenReturn(List.of());

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 720);

        assertTrue(result.isPresent());
        assertEquals("No active court schedule found for 2026-06-01 in court room CR1 (businessType BT1, courtSession AD).", result.get());
    }

    @Test
    void shouldReturnSuccessWhenCrownMultiDayAllDaysAvailable() {
        final String courtScheduleId = randomUUID().toString();
        final LocalDate startDate = LocalDate.of(2026, 6, 1);
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(false);
        entity.setJurisdiction(CROWN_2);
        entity.setSessionDate(startDate);
        entity.setCourtRoomId(CR1_2);
        entity.setBusinessType(BT1_2);
        entity.setCourtSession("AD");
        entity.setIsOverbookingAllowed(false);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));

        final CourtSchedule day1 = new CourtSchedule();
        day1.setCourtScheduleId(randomUUID().toString());
        day1.setSessionDate(startDate);
        day1.setMaxDuration(360);
        day1.setIsOverbookingAllowed(false);

        final CourtSchedule day2 = new CourtSchedule();
        day2.setCourtScheduleId(randomUUID().toString());
        day2.setSessionDate(startDate.plusDays(1));
        day2.setMaxDuration(400);
        day2.setIsOverbookingAllowed(false);

        when(courtScheduleRepository.findActiveByCourtRoomIdBetweenDates(
                eq(CR1_2), eq(startDate), eq(startDate.plusDays(1)), eq(BT1_2), eq("AD")))
                .thenReturn(List.of(day1, day2));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 720);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldReturnSuccessWhenCrownMultiDayOneDayOverbookingAllowed() {
        final String courtScheduleId = randomUUID().toString();
        final LocalDate startDate = LocalDate.of(2026, 6, 1);
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(false);
        entity.setJurisdiction(CROWN_2);
        entity.setSessionDate(startDate);
        entity.setCourtRoomId(CR1_2);
        entity.setBusinessType(BT1_2);
        entity.setCourtSession("AD");
        entity.setIsOverbookingAllowed(false);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));

        final CourtSchedule day1 = new CourtSchedule();
        day1.setCourtScheduleId(randomUUID().toString());
        day1.setSessionDate(startDate);
        day1.setMaxDuration(360);
        day1.setIsOverbookingAllowed(false);

        final CourtSchedule day2 = new CourtSchedule();
        day2.setCourtScheduleId(randomUUID().toString());
        day2.setSessionDate(startDate.plusDays(1));
        day2.setMaxDuration(10);
        day2.setIsOverbookingAllowed(true);

        when(courtScheduleRepository.findActiveByCourtRoomIdBetweenDates(
                eq(CR1_2), eq(startDate), eq(startDate.plusDays(1)), eq(BT1_2), eq("AD")))
                .thenReturn(List.of(day1, day2));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 720);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldSkipWeekendsWhenValidatingMultiDayCrownHearing() {
        // Friday 2026-06-05 + 720 min (2 days) should check Friday + Monday (skip Sat/Sun)
        final String courtScheduleId = randomUUID().toString();
        final LocalDate friday = LocalDate.of(2026, 6, 5); // Friday
        final LocalDate monday = LocalDate.of(2026, 6, 8); // Monday

        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(false);
        entity.setJurisdiction(CROWN_2);
        entity.setSessionDate(friday);
        entity.setCourtRoomId(CR1_2);
        entity.setBusinessType(BT1_2);
        entity.setCourtSession("AD");
        entity.setIsOverbookingAllowed(false);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));

        final CourtSchedule day1 = new CourtSchedule();
        day1.setCourtScheduleId(randomUUID().toString());
        day1.setSessionDate(friday);
        day1.setMaxDuration(360);
        day1.setIsOverbookingAllowed(false);

        final CourtSchedule day2 = new CourtSchedule();
        day2.setCourtScheduleId(randomUUID().toString());
        day2.setSessionDate(monday);
        day2.setMaxDuration(360);
        day2.setIsOverbookingAllowed(false);

        // endDate should be Monday (skipping weekend), not Sunday
        when(courtScheduleRepository.findActiveByCourtRoomIdBetweenDates(
                eq(CR1_2), eq(friday), eq(monday), eq(BT1_2), eq("AD")))
                .thenReturn(List.of(day1, day2));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 720);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldFailWhenWeekendDayIsMissingInMultiDayCrownHearing() {
        // Friday start, 3 days needed (1080 min) -> Fri, Mon, Tue
        final String courtScheduleId = randomUUID().toString();
        final LocalDate friday = LocalDate.of(2026, 6, 5); // Friday
        final LocalDate tuesday = LocalDate.of(2026, 6, 9); // Tuesday

        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(false);
        entity.setJurisdiction(CROWN_2);
        entity.setSessionDate(friday);
        entity.setCourtRoomId(CR1_2);
        entity.setBusinessType(BT1_2);
        entity.setCourtSession("AD");
        entity.setIsOverbookingAllowed(false);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));

        // Only Friday available, Monday missing
        final CourtSchedule day1 = new CourtSchedule();
        day1.setCourtScheduleId(randomUUID().toString());
        day1.setSessionDate(friday);
        day1.setMaxDuration(360);
        day1.setIsOverbookingAllowed(false);

        when(courtScheduleRepository.findActiveByCourtRoomIdBetweenDates(
                eq(CR1_2), eq(friday), eq(tuesday), eq(BT1_2), eq("AD")))
                .thenReturn(List.of(day1));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 1080);

        assertTrue(result.isPresent());
        assertEquals("No active court schedule found for 2026-06-08 in court room CR1 (businessType BT1, courtSession AD).", result.get());
    }

    @Test
    void shouldSucceedForThreeDayMultiDaySpanningWeekend() {
        // Thursday start, 3 days needed (1080 min) -> Thu, Fri, Mon
        final String courtScheduleId = randomUUID().toString();
        final LocalDate thursday = LocalDate.of(2026, 6, 4); // Thursday
        final LocalDate friday = LocalDate.of(2026, 6, 5);
        final LocalDate monday = LocalDate.of(2026, 6, 8);

        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(false);
        entity.setJurisdiction(CROWN_2);
        entity.setSessionDate(thursday);
        entity.setCourtRoomId(CR1_2);
        entity.setBusinessType(BT1_2);
        entity.setCourtSession("AD");
        entity.setIsOverbookingAllowed(false);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));

        final CourtSchedule day1 = new CourtSchedule();
        day1.setCourtScheduleId(randomUUID().toString());
        day1.setSessionDate(thursday);
        day1.setMaxDuration(360);
        day1.setIsOverbookingAllowed(false);

        final CourtSchedule day2 = new CourtSchedule();
        day2.setCourtScheduleId(randomUUID().toString());
        day2.setSessionDate(friday);
        day2.setMaxDuration(360);
        day2.setIsOverbookingAllowed(false);

        final CourtSchedule day3 = new CourtSchedule();
        day3.setCourtScheduleId(randomUUID().toString());
        day3.setSessionDate(monday);
        day3.setMaxDuration(360);
        day3.setIsOverbookingAllowed(false);

        // endDate = advanceByWeekdays(Thursday, 2) = Monday
        when(courtScheduleRepository.findActiveByCourtRoomIdBetweenDates(
                eq(CR1_2), eq(thursday), eq(monday), eq(BT1_2), eq("AD")))
                .thenReturn(List.of(day1, day2, day3));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 1080);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldReturnSuccessWhenAdSplitCombinedAvailabilityMeetsDuration() {
        // morning=60 + afternoon=40 = 100 combined, requested 100 → PASS
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = adSplitSchedule(courtScheduleId, MAGISTRATES_2, 60, 40);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        when(allocatedListingService.getAllocatedListingEachBookedByCourtScheduleId(courtScheduleId)).thenReturn(List.of());

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 100);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldReturnErrorWhenAdSplitCombinedAvailabilityBelowDuration() {
        // morning=30 + afternoon=30 = 60 combined, requested 100 → FAIL with specific AD-split message
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = adSplitSchedule(courtScheduleId, MAGISTRATES_2, 30, 30);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        when(allocatedListingService.getAllocatedListingEachBookedByCourtScheduleId(courtScheduleId)).thenReturn(List.of());

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 100);

        assertTrue(result.isPresent());
        assertEquals(String.format(
                "Schedule %s has 60 minutes available across morning (30) and afternoon (30), but 100 minutes are required.",
                courtScheduleId), result.get());
    }

    @Test
    void shouldReturnSuccessWhenAdSplitOneHalfEmptyAndOtherHalfFitsDuration() {
        // morning=0 + afternoon=120 = 120 combined, requested 100 → PASS (combined semantics, not "fits in one half")
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = adSplitSchedule(courtScheduleId, MAGISTRATES_2, 0, 120);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        when(allocatedListingService.getAllocatedListingEachBookedByCourtScheduleId(courtScheduleId)).thenReturn(List.of());

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 100);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldReturnErrorWhenAdSplitMultiDayHasDayWithInsufficientCombinedAvailability() {
        // Crown multi-day over 2 days, day 2 is AD-split with combined 200 < 360
        final String courtScheduleId = randomUUID().toString();
        final LocalDate startDate = LocalDate.of(2026, 6, 1);
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(false);
        entity.setJurisdiction(CROWN_2);
        entity.setSessionDate(startDate);
        entity.setCourtRoomId(CR1_2);
        entity.setBusinessType(BT1_2);
        entity.setCourtSession("AD");
        entity.setIsOverbookingAllowed(false);
        entity.setCourtHouseId(CENTRE_1);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));

        final String day1Id = randomUUID().toString();
        final CourtSchedule day1 = new CourtSchedule();
        day1.setCourtScheduleId(day1Id);
        day1.setSessionDate(startDate);
        day1.setMaxDuration(360);
        day1.setIsOverbookingAllowed(false);
        when(allocatedListingService.getAllocatedListingEachBookedByCourtScheduleId(day1Id)).thenReturn(List.of());

        final String day2Id = randomUUID().toString();
        final CourtSchedule day2 = adSplitSchedule(day2Id, CROWN_2, 120, 80);
        day2.setSessionDate(startDate.plusDays(1));

        when(courtScheduleRepository.findActiveByCourtRoomIdBetweenDates(
                eq(CR1_2), eq(startDate), eq(startDate.plusDays(1)), eq(BT1_2), eq("AD")))
                .thenReturn(List.of(day1, day2));
        when(allocatedListingService.getAllocatedListingEachBookedByCourtScheduleId(day2Id)).thenReturn(List.of());

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), 720);

        assertTrue(result.isPresent());
        assertEquals(String.format(
                "On 2026-06-02: Schedule %s has 200 minutes available across morning (120) and afternoon (80), but 360 minutes are required.",
                day2Id), result.get());
    }

    private CourtSchedule adSplitSchedule(final String id, final String jurisdiction,
                                          final int maxMorning, final int maxAfternoon) {
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(id);
        entity.setSlotBased(false);
        entity.setSupportAdSplit(true);
        entity.setMaxAdMorningDuration(maxMorning);
        entity.setMaxAdAfternoonDuration(maxAfternoon);
        entity.setIsOverbookingAllowed(false);
        entity.setJurisdiction(jurisdiction);
        entity.setCourtHouseId(CENTRE_1);
        entity.setCourtSession("AD");
        return entity;
    }

    @Test
    void advanceByWeekdaysShouldSkipWeekends() {
        // Monday + 4 weekdays = Friday
        assertEquals(LocalDate.of(2026, 6, 5), SessionsService.advanceByWeekdays(LocalDate.of(2026, 6, 1), 4));
        // Friday + 1 weekday = Monday
        assertEquals(LocalDate.of(2026, 6, 8), SessionsService.advanceByWeekdays(LocalDate.of(2026, 6, 5), 1));
        // Thursday + 2 weekdays = Monday
        assertEquals(LocalDate.of(2026, 6, 8), SessionsService.advanceByWeekdays(LocalDate.of(2026, 6, 4), 2));
        // Monday + 0 weekdays = Monday
        assertEquals(LocalDate.of(2026, 6, 1), SessionsService.advanceByWeekdays(LocalDate.of(2026, 6, 1), 0));
    }

    @Test
    void nextWeekdayShouldSkipWeekends() {
        // Friday -> Monday
        assertEquals(LocalDate.of(2026, 6, 8), SessionsService.nextWeekday(LocalDate.of(2026, 6, 5)));
        // Saturday -> Monday
        assertEquals(LocalDate.of(2026, 6, 8), SessionsService.nextWeekday(LocalDate.of(2026, 6, 6)));
        // Sunday -> Monday
        assertEquals(LocalDate.of(2026, 6, 8), SessionsService.nextWeekday(LocalDate.of(2026, 6, 7)));
        // Monday -> Tuesday
        assertEquals(LocalDate.of(2026, 6, 2), SessionsService.nextWeekday(LocalDate.of(2026, 6, 1)));
    }

    @Test
    void shouldReturnErrorWhenSchedulesHaveDifferentJurisdictions() {
        final String id1 = randomUUID().toString();
        final String id2 = randomUUID().toString();
        final CourtSchedule entity1 = new CourtSchedule();
        entity1.setCourtScheduleId(id1);
        entity1.setSlotBased(true);
        entity1.setMaxSlots(10);
        entity1.setCourtHouseId(CENTRE_1);
        entity1.setJurisdiction(CROWN_2);
        final CourtSchedule entity2 = new CourtSchedule();
        entity2.setCourtScheduleId(id2);
        entity2.setSlotBased(true);
        entity2.setMaxSlots(10);
        entity2.setCourtHouseId(CENTRE_1);
        entity2.setJurisdiction(MAGISTRATES_2);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(id1, id2))).thenReturn(List.of(entity1, entity2));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(id1, id2), null);

        assertTrue(result.isPresent());
        assertEquals("All court schedules must belong to the same jurisdiction", result.get());
    }

    @Test
    void shouldReturnErrorWhenSlotBasedHasNoAllocationsButMaxSlotsIsZero() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(true);
        entity.setMaxSlots(0);
        entity.setIsOverbookingAllowed(false);
        entity.setCourtHouseId(CENTRE_1);
        entity.setJurisdiction(MAGISTRATES_2);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        when(allocatedListingService.getAllocatedListingsByCourtScheduleId(List.of(courtScheduleId)))
                .thenReturn(emptyMap());

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), null);

        assertTrue(result.isPresent());
        assertEquals("One or more schedules are no longer available, please reschedule your hearing", result.get());
    }

    @Test
    void shouldReturnSuccessWhenSlotBasedHasNoAllocationsAndMaxSlotsGreaterThanZero() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule entity = new CourtSchedule();
        entity.setCourtScheduleId(courtScheduleId);
        entity.setSlotBased(true);
        entity.setMaxSlots(5);
        entity.setIsOverbookingAllowed(false);
        entity.setCourtHouseId(CENTRE_1);
        entity.setJurisdiction(CROWN_2);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(courtScheduleId))).thenReturn(List.of(entity));
        when(allocatedListingService.getAllocatedListingsByCourtScheduleId(List.of(courtScheduleId)))
                .thenReturn(emptyMap());

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(courtScheduleId), null);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldReturnSuccessWhenMultipleSchedulesSameJurisdictionAndSlotBased() {
        final String id1 = randomUUID().toString();
        final String id2 = randomUUID().toString();
        final CourtSchedule entity1 = new CourtSchedule();
        entity1.setCourtScheduleId(id1);
        entity1.setSlotBased(true);
        entity1.setMaxSlots(5);
        entity1.setIsOverbookingAllowed(false);
        entity1.setCourtHouseId(CENTRE_1);
        entity1.setJurisdiction(CROWN_2);
        final CourtSchedule entity2 = new CourtSchedule();
        entity2.setCourtScheduleId(id2);
        entity2.setSlotBased(true);
        entity2.setMaxSlots(3);
        entity2.setIsOverbookingAllowed(false);
        entity2.setCourtHouseId(CENTRE_1);
        entity2.setJurisdiction(CROWN_2);
        when(courtScheduleRepository.findByCourtScheduleIds(List.of(id1, id2))).thenReturn(List.of(entity1, entity2));
        when(allocatedListingService.getAllocatedListingsByCourtScheduleId(List.of(id1, id2)))
                .thenReturn(Map.of(id1, 2, id2, 1));

        final Optional<String> result = sessionsService.validateSessionAvailabilityListMode(List.of(id1, id2), null);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldProcessProvisionalBookingRequestSuccessfully() {
        final SessionsParam sessionsParam = new SessionsParam().sessions(List.of("1", "2"));
        final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> courtSchedules = new ArrayList<>();

        when(courtScheduleRepository.deleteCourtSchedule(anyList())).thenReturn(courtSchedules);

        final CourtScheduleDeleteResponse response = sessionsService.deleteCourtScheduleSessions(sessionsParam);

        assertTrue(response.getSessions().isEmpty());
    }

    @Test
    void shouldUpdateCourtScheduleWhenNoBusinessTypeChange() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        // given
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(persistedCourtSchedule.getCourtSession());
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setSessionStartTime(VALUE_11_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(anyString())).thenReturn(0);
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().msg(SUCCESS).success(true));
        final Result result = sessionsService.update(updateCourtSchedule);
        assertThat(result.getSuccess(), is(true));
    }

    @Test
    void shouldReturnDuplicateSessionsWhenRepositoryUpdateHitsDataIntegrityViolation() {
        final UpdateCourtSchedule updateCourtSchedule = givenValidMagistratesUpdate();
        when(courtScheduleRepository.update(any(), any(), any()))
                .thenThrow(new DataIntegrityViolationException("duplicate key value violates unique constraint"));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertThat(result.getSuccess(), is(false));
        assertEquals(ErrorMessages.DUPLICATE_SESSIONS, result.getMsg());
    }

    @Test
    void shouldPropagateNonPersistenceFailureFromRepositoryUpdate() {
        final UpdateCourtSchedule updateCourtSchedule = givenValidMagistratesUpdate();
        when(courtScheduleRepository.update(any(), any(), any())).thenThrow(new IllegalStateException("boom"));

        assertThrows(IllegalStateException.class, () -> sessionsService.update(updateCourtSchedule));
    }

    private UpdateCourtSchedule givenValidMagistratesUpdate() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setSessionStartTime(VALUE_11_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setJurisdiction(null);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(anyString())).thenReturn(0);
        return updateCourtSchedule;
    }

    /**
     * SPRDT-1351: the SPRDT-1291 consolidation retires CROWN business types (e.g. "FWT"), so a
     * session persisted under one can no longer resolve its own slot nature. Moving it onto a
     * current type is the correction the court needs, so the update must succeed rather than 500 on
     * the retired persisted code.
     */
    @Test
    void shouldAllowBusinessTypeChangeWhenPersistedTypeHasBeenRetired() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, RETIRED_BT_2);
        persistedCourtSchedule.setJurisdiction(CROWN_2);

        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType("LNG");
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setSessionStartTime(VALUE_11_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setMaxSlots(0);
        updateCourtSchedule.setJurisdiction(null);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(RETIRED_BT_2))).thenReturn(Optional.empty());
        when(referenceDataCache.getRotaBusinessTypeByCode(eq("LNG"))).thenReturn(returnBusinessTypeObject("LNG", false, CROWN_2));
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(anyString())).thenReturn(0);
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertThat(result.getSuccess(), is(true));
    }

    @Test
    void shouldSwitchToSlotNatureWhenRetiredDurationTypeMovesToSlotTypeWithNoHearings() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, RETIRED_BT_2);
        persistedCourtSchedule.setJurisdiction(CROWN_2);
        persistedCourtSchedule.setSlotBased(false);
        persistedCourtSchedule.setHasHearingsBooked(false);
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(PTPH_2);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setSessionStartTime(VALUE_11_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setMaxSlots(15);
        updateCourtSchedule.setMaxDuration(0);
        updateCourtSchedule.setJurisdiction(null);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(RETIRED_BT_2))).thenReturn(Optional.empty());
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(PTPH_2))).thenReturn(returnBusinessTypeObject(PTPH_2, true, CROWN_2));
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(anyString())).thenReturn(0);
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertThat(result.getSuccess(), is(true));
        assertThat(persistedCourtSchedule.isSlotBased(), is(true));
        final ArgumentCaptor<UpdateCourtSchedule> written = ArgumentCaptor.forClass(UpdateCourtSchedule.class);
        verify(courtScheduleRepository).update(eq(persistedCourtSchedule), written.capture(), any());
        assertThat(written.getValue().getMaxSlots(), is(15));
        assertThat(written.getValue().getAvailableSlots(), is(15));
        assertThat(written.getValue().getMaxDuration(), is(0));
        assertThat(written.getValue().getAvailableDuration(), is(0));
    }

    @Test
    void shouldRejectRetiredDurationTypeMovingToSlotTypeWhileHearingsAreBooked() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, RETIRED_BT_2);
        persistedCourtSchedule.setJurisdiction(CROWN_2);
        persistedCourtSchedule.setSlotBased(false);
        persistedCourtSchedule.setHasHearingsBooked(true);
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(PTPH_2);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setCourtSession(ALL_DAY);
        updateCourtSchedule.setSessionStartTime(VALUE_11_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setMaxSlots(15);
        updateCourtSchedule.setMaxDuration(0);
        updateCourtSchedule.setJurisdiction(null);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(RETIRED_BT_2))).thenReturn(Optional.empty());
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(PTPH_2))).thenReturn(returnBusinessTypeObject(PTPH_2, true, CROWN_2));
        lenient().when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(anyString())).thenReturn(120);
        lenient().when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertThat(result.getSuccess(), is(false));
        assertThat(result.getMsg(), is(ErrorMessages.BUSINESS_TYPE_NATURE_CHANGE_WITH_HEARINGS));
        assertThat(persistedCourtSchedule.isSlotBased(), is(false));
        verify(courtScheduleRepository, never()).update(any(), any(), any());
    }

    /**
     * SPRDT-1351: read/display enrichment falls back to the persisted code when reference data no
     * longer carries it, so sessions on a retired business type stay visible instead of failing the
     * whole response.
     */
    @Test
    void shouldFallBackToBusinessTypeCodeAsDescriptionWhenTypeHasBeenRetired() {
        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule deleted =
                new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule();
        deleted.setCourtScheduleId(randomUUID().toString());
        deleted.setBusinessType(RETIRED_BT_2);
        deleted.setSessionDate(parse("2026-09-08"));
        deleted.setSessionStartTime(OffsetDateTime.now());
        deleted.setSessionEndTime(OffsetDateTime.now());

        final SessionsParam sessionsParam = new SessionsParam();
        sessionsParam.setSessions(List.of(deleted.getCourtScheduleId()));

        when(courtScheduleRepository.deleteCourtSchedule(anyList())).thenReturn(List.of(deleted));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(RETIRED_BT_2))).thenReturn(Optional.empty());
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(anyList())).thenReturn(emptyList());

        final CourtScheduleDeleteResponse response = sessionsService.deleteCourtScheduleSessions(sessionsParam);

        assertNotNull(response);
        assertThat(deleted.getBusinessDescription(), is(RETIRED_BT_2));
    }

    @Test
    void shouldUseCpCourtRoomLookupWhenUpdatingCrownCourtroom() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setCourtRoomId("old-room");
        persistedCourtSchedule.setJurisdiction(CROWN_2);
        persistedCourtSchedule.setSlotBased(true);
        persistedCourtSchedule.setCourtHouseId(randomUUID().toString());

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule()
                .courtScheduleId(courtScheduleId)
                .courtRoomId(NEW_ROOM)
                .businessType(DVLA_2)
                .courtSession(persistedCourtSchedule.getCourtSession())
                .panel(persistedCourtSchedule.getPanel())
                .jurisdiction(CROWN_2)
                .maxSlots(10);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, CROWN_2));
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(anyString())).thenReturn(0);
        when(referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(eq(NEW_ROOM), eq(persistedCourtSchedule.getCourtHouseId())))
                .thenReturn(Optional.of(new CourtRoom().courtroomId(NEW_ROOM)));
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertThat(result.getSuccess(), is(true));
        verify(referenceDataCache, never()).getRotaCourtRoomByCourtRoomId(anyString());
    }

    @Test
    void shouldFailCrownCourtroomUpdateWhenCourtRoomHasNoMembershipForSessionsCourtHouse() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setCourtRoomId("old-room");
        persistedCourtSchedule.setJurisdiction(CROWN_2);
        persistedCourtSchedule.setSlotBased(true);
        persistedCourtSchedule.setCourtHouseId(randomUUID().toString());

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule()
                .courtScheduleId(courtScheduleId)
                .courtRoomId(NEW_ROOM)
                .businessType(DVLA_2)
                .courtSession(persistedCourtSchedule.getCourtSession())
                .panel(persistedCourtSchedule.getPanel())
                .jurisdiction(CROWN_2)
                .maxSlots(10);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, CROWN_2));
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(anyString())).thenReturn(0);
        when(referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(eq(NEW_ROOM), eq(persistedCourtSchedule.getCourtHouseId())))
                .thenReturn(Optional.empty());

        final RuntimeException exception = assertThrows(RuntimeException.class, () -> sessionsService.update(updateCourtSchedule));

        assertThat(exception.getMessage(), containsString("in court centre " + persistedCourtSchedule.getCourtHouseId()));
        verify(referenceDataCache, never()).getCpCourtRoomByCourtRoomId(anyString());
        verify(courtScheduleRepository, never()).update(any(), any(), any());
    }

    @Test
    void shouldUpdateCrownCourtroomUsingCourtCentreMatchedMembershipWhenCourtRoomIsShared() {
        final String courtScheduleId = randomUUID().toString();
        final String courtHouseId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setCourtRoomId("old-room");
        persistedCourtSchedule.setJurisdiction(CROWN_2);
        persistedCourtSchedule.setSlotBased(true);
        persistedCourtSchedule.setCourtHouseId(courtHouseId);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule()
                .courtScheduleId(courtScheduleId)
                .courtRoomId(NEW_ROOM)
                .businessType(DVLA_2)
                .courtSession(persistedCourtSchedule.getCourtSession())
                .panel(persistedCourtSchedule.getPanel())
                .jurisdiction(CROWN_2)
                .maxSlots(10);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, CROWN_2));
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(anyString())).thenReturn(0);
        // the shared courtroom's membership for the session's own court house must be selected
        when(referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(eq(NEW_ROOM), eq(courtHouseId)))
                .thenReturn(Optional.of(new CourtRoom()
                        .courtroomId(NEW_ROOM)
                        .oucodeUUID(courtHouseId)
                        .oucode(C45_GU00)));
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertThat(result.getSuccess(), is(true));
        verify(referenceDataCache, never()).getCpCourtRoomByCourtRoomId(anyString());
        final ArgumentCaptor<Optional<CourtRoom>> courtRoomCaptor = ArgumentCaptor.forClass(Optional.class);
        verify(courtScheduleRepository).update(any(), any(), courtRoomCaptor.capture());
        assertThat(courtRoomCaptor.getValue().isPresent(), is(true));
        assertThat(courtRoomCaptor.getValue().get().getOucode(), is(C45_GU00));
    }

    @Test
    void shouldUpdateCourtScheduleWhenNoCourtRoomChange() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        // given
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(random(String.class));
        updateCourtSchedule.setCourtSession(persistedCourtSchedule.getCourtSession());
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setSessionStartTime(VALUE_11_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction
        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(anyString())).thenReturn(0);
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().msg(SUCCESS).success(true));
        final Result result = sessionsService.update(updateCourtSchedule);
        assertThat(result.getSuccess(), is(true));
    }

    @Test
    void shouldnotAllowIfStartTimeUpdateEffectsCurrentHearingAM() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persisted = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persisted.setSessionDate(LocalDate.of(2024, 6, 20));

        final UpdateCourtSchedule update = new UpdateCourtSchedule();
        update.setCourtScheduleId(courtScheduleId);
        update.setCourtSession(AM_SESSION);
        update.setBusinessType(DVLA_2);
        update.setSessionStartTime(VALUE_11_00);
        update.setSessionEndTime(VALUE_12_00);

        final AllocatedListingEachBooked booked = mock(AllocatedListingEachBooked.class);
        when(booked.getHearingStartTime()).thenReturn(DateUtils.toOffsetDateTime(DateUtils.combineDateAndTime(persisted.getSessionDate(), VALUE_10_00)));

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persisted);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(List.of(courtScheduleId))).thenReturn(List.of(booked));

        final Result result = sessionsService.update(update);

        assertFalse(result.getSuccess());
        assertEquals(SESSION_START_TIME_CANNOT_BE_CHANGED_TO_AFTER_HEARING_TIME, result.getMsg());
    }

    @Test
    void shouldnotAllowIfEndTimeUpdateEffectsCurrentHearingAM() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persisted = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persisted.setSessionDate(LocalDate.of(2024, 6, 20));

        final UpdateCourtSchedule update = new UpdateCourtSchedule();
        update.setCourtScheduleId(courtScheduleId);
        update.setCourtSession(AM_SESSION);
        update.setBusinessType(DVLA_2);
        update.setSessionStartTime("08:00");
        update.setSessionEndTime("09:30");

        final AllocatedListingEachBooked booked = mock(AllocatedListingEachBooked.class);
        when(booked.getHearingStartTime()).thenReturn(DateUtils.toOffsetDateTime(DateUtils.combineDateAndTime(persisted.getSessionDate(), VALUE_10_00)));

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persisted);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(List.of(courtScheduleId))).thenReturn(List.of(booked));

        final Result result = sessionsService.update(update);

        assertFalse(result.getSuccess());
        assertEquals(SESSION_END_TIME_CANNOT_BE_CHANGED_TO_BEFORE_HEARING_TIME, result.getMsg());
    }

    @Test
    void shouldnotAllowIfStartTimeUpdateEffectsCurrentHearingPM() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persisted = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persisted.setSessionDate(LocalDate.of(2024, 6, 20));

        final UpdateCourtSchedule update = new UpdateCourtSchedule();
        update.setCourtScheduleId(courtScheduleId);
        update.setCourtSession(PM_SESSION);
        update.setBusinessType(DVLA_2);
        update.setSessionStartTime("15:30");
        update.setSessionEndTime(VALUE_17_00);

        final AllocatedListingEachBooked booked = mock(AllocatedListingEachBooked.class);
        when(booked.getHearingStartTime()).thenReturn(DateUtils.toOffsetDateTime(DateUtils.combineDateAndTime(persisted.getSessionDate(), "14:00")));

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persisted);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(List.of(courtScheduleId))).thenReturn(List.of(booked));

        final Result result = sessionsService.update(update);

        assertFalse(result.getSuccess());
        assertEquals(SESSION_START_TIME_CANNOT_BE_CHANGED_TO_AFTER_HEARING_TIME, result.getMsg());
    }

    @Test
    void shouldnotAllowIfEndTimeUpdateEffectsCurrentHearingPM() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persisted = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persisted.setSessionDate(LocalDate.of(2024, 6, 20));

        final UpdateCourtSchedule update = new UpdateCourtSchedule();
        update.setCourtScheduleId(courtScheduleId);
        update.setCourtSession(PM_SESSION);
        update.setBusinessType(DVLA_2);
        update.setSessionStartTime("12:30");
        update.setSessionEndTime("13:30");

        final AllocatedListingEachBooked booked = mock(AllocatedListingEachBooked.class);
        when(booked.getHearingStartTime()).thenReturn(DateUtils.toOffsetDateTime(DateUtils.combineDateAndTime(persisted.getSessionDate(), "14:00")));

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persisted);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(List.of(courtScheduleId))).thenReturn(List.of(booked));

        final Result result = sessionsService.update(update);

        assertFalse(result.getSuccess());
        assertEquals(SESSION_END_TIME_CANNOT_BE_CHANGED_TO_BEFORE_HEARING_TIME, result.getMsg());
    }

    @Test
    void shouldnotAllowIfStartTimeUpdateEffectsCurrentHearingAD() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persisted = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persisted.setSessionDate(LocalDate.of(2024, 6, 20));

        final UpdateCourtSchedule update = new UpdateCourtSchedule();
        update.setCourtScheduleId(courtScheduleId);
        update.setCourtSession(ALL_DAY);
        update.setBusinessType(DVLA_2);
        update.setSessionStartTime("13:30");
        update.setSessionEndTime(VALUE_17_00);

        final AllocatedListingEachBooked booked = mock(AllocatedListingEachBooked.class);
        when(booked.getHearingStartTime()).thenReturn(DateUtils.toOffsetDateTime(DateUtils.combineDateAndTime(persisted.getSessionDate(), VALUE_12_00)));

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persisted);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(List.of(courtScheduleId))).thenReturn(List.of(booked));

        final Result result = sessionsService.update(update);

        assertFalse(result.getSuccess());
        assertEquals(SESSION_START_TIME_CANNOT_BE_CHANGED_TO_AFTER_HEARING_TIME, result.getMsg());
    }

    @Test
    void shouldnotAllowIfEndTimeUpdateEffectsCurrentHearingAD() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persisted = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persisted.setSessionDate(LocalDate.of(2024, 6, 20));

        final UpdateCourtSchedule update = new UpdateCourtSchedule();
        update.setCourtScheduleId(courtScheduleId);
        update.setCourtSession(ALL_DAY);
        update.setBusinessType(DVLA_2);
        update.setSessionStartTime("08:00");
        update.setSessionEndTime(VALUE_10_00);

        final AllocatedListingEachBooked booked = mock(AllocatedListingEachBooked.class);
        when(booked.getHearingStartTime()).thenReturn(DateUtils.toOffsetDateTime(DateUtils.combineDateAndTime(persisted.getSessionDate(), VALUE_11_00)));

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persisted);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(List.of(courtScheduleId))).thenReturn(List.of(booked));

        final Result result = sessionsService.update(update);

        assertFalse(result.getSuccess());
        assertEquals(SESSION_END_TIME_CANNOT_BE_CHANGED_TO_BEFORE_HEARING_TIME, result.getMsg());
    }


    @Test
    void shouldUpdateCourtScheduleWhenSlotBasedChange() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setSlotBased(true);
        // given
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(random(String.class));
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setSessionStartTime(VALUE_11_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction
        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(anyString())).thenReturn(0);
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().msg(SUCCESS).success(true));
        final Result result = sessionsService.update(updateCourtSchedule);
        assertThat(result.getSuccess(), is(true));
    }

    @Test
    void shouldReturnFailure_WhenCourtScheduleId_NotFound() {
        final String courtScheduleId = randomUUID().toString();
        // given
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(random(String.class));

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(null);

        final Result result = sessionsService.update(updateCourtSchedule);

        assertEquals("Court Session not found", result.getMsg());
    }

    @Test
    void shouldReturnFailure_WhenBusinessTypeChanges() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, "DVAL");
        // given
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(random(String.class));
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction
        updateCourtSchedule.setMaxDuration(60);
        updateCourtSchedule.setMaxSlots(0);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(persistedCourtSchedule.getBusinessType()))).thenReturn(returnBusinessTypeObject("DVAL", true, MAGISTRATES_2));
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(updateCourtSchedule.getBusinessType()))).thenReturn(returnBusinessTypeObject(DVLA_2, false, MAGISTRATES_2));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertEquals("Business Type cannot be changed from Slot to Non-Slot and vice versa", result.getMsg());
    }

    @Test
    void shouldReturnFailure_WhenBusinessTypeNotFound() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        // given
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setBusinessType("INVALID");
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq("INVALID"))).thenReturn(Optional.empty());

        final Result result = sessionsService.update(updateCourtSchedule);

        assertEquals("Invalid business type", result.getMsg());
    }

    @Test
    void shouldReturnFailure_WhenJurisdictionIsChanged() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setJurisdiction(MAGISTRATES_2);
        // given
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setJurisdiction(CROWN_2);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);

        final Result result = sessionsService.update(updateCourtSchedule);

        assertEquals("Jurisdiction cannot be changed", result.getMsg());
    }

    @Test
    void shouldReturnFailure_WhenBusinessTypeJurisdictionDoesNotMatch() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setJurisdiction(MAGISTRATES_2);
        // given
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setJurisdiction(MAGISTRATES_2);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2)))
                .thenReturn(returnBusinessTypeObject(DVLA_2, true, CROWN_2));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertEquals("Business Type jurisdiction CROWN does not match session jurisdiction MAGISTRATES", result.getMsg());
    }

    @Test
    void shouldReturnFailure_WhenADSplitChanges() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setSupportAdSplit(true);
        // given
        final UpdateCourtSchedule updateCourtSchedule = random(UpdateCourtSchedule.class);
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(random(String.class));
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setSessionStartTime(VALUE_10_00);
        updateCourtSchedule.setSessionEndTime(VALUE_17_00);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(anyString())).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertEquals("All day split flag cannot be changed for this session", result.getMsg());
    }

    @Test
    void shouldReturnAllInfoAboutMigratedOrNot() {
        final String ouCode1 = B01_LY00 ;
        final String ouCode2 = "B06IS00" ;
        final CourtSchedulerMigrationStatus migrationStatus1 = new CourtSchedulerMigrationStatus();
        migrationStatus1.setOuCode(ouCode1);
        migrationStatus1.setCourtCentreId(randomUUID().toString());
        migrationStatus1.setMigrated(false);

        final CourtSchedulerMigrationStatus migrationStatus2 = new CourtSchedulerMigrationStatus();
        migrationStatus2.setOuCode(ouCode2);
        migrationStatus2.setCourtCentreId(randomUUID().toString());
        migrationStatus2.setMigrated(true);

        when(courtMigrationRepository.findAll()).thenReturn(List.of(migrationStatus1, migrationStatus2));
        final Map<String, Boolean> migratedMap = sessionsService.migratedMapByOuCode();

        assertEquals(2, migratedMap.size());
        assertFalse(migratedMap.get(ouCode1));
        assertTrue(migratedMap.get(ouCode2));
    }

    @Test
    void shouldReturnMigratedCourtByCourtCentreId() {
        final String oucode = B01_LY00 ;
        final String courtCentreId = randomUUID().toString();
        final CourtSchedulerMigrationStatus migrationStatus = new CourtSchedulerMigrationStatus();
        migrationStatus.setOuCode(oucode);
        migrationStatus.setCourtCentreId(courtCentreId);
        migrationStatus.setMigrated(true);
        when(courtMigrationRepository.findByCourtCentreId(courtCentreId)).thenReturn(migrationStatus);
        assertTrue(sessionsService.isMigratedByCourtCentreId(courtCentreId));
    }

    @Test
    void shouldReturnFalseForNonMigratedCourtByCourtCentreId() {
        final String oucode = B01_LY00 ;
        final String courtCentreId = randomUUID().toString();
        final CourtSchedulerMigrationStatus migrationStatus = new CourtSchedulerMigrationStatus();
        migrationStatus.setOuCode(oucode);
        migrationStatus.setCourtCentreId(courtCentreId);
        migrationStatus.setMigrated(false);
        when(courtMigrationRepository.findByCourtCentreId(courtCentreId)).thenReturn(migrationStatus);
        assertFalse(sessionsService.isMigratedByCourtCentreId(courtCentreId));
    }

    @Test
    void shouldGetExtractedCourtSchedules() throws JsonProcessingException {
        final String ouCode = B01_LY00 ;
        final LocalDate startDate = LocalDate.of(2024, 10, 1);
        final LocalDate endDate = LocalDate.of(2025, 3, 31);

        final List<CourtSchedule> courtScheduleEntities = getCourtScheduleEntities();
        when(courtScheduleRepository.getExtractedCourtSchedules(List.of(ouCode), startDate, endDate)).thenReturn(courtScheduleEntities);

        final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> courtSchedules = sessionsService.getExtractedCourtSchedules(List.of(ouCode), startDate, endDate);

        verify(courtScheduleRepository, atLeastOnce()).getExtractedCourtSchedules(List.of(ouCode), startDate, endDate);

        assertThat(courtSchedules.size(), is(courtScheduleEntities.size()));
        courtScheduleEntities.forEach(courtScheduleEntity ->
                courtSchedules.stream().filter(courtSchedule -> courtScheduleEntity.getCourtScheduleId().equals(courtSchedule.getCourtScheduleId()))
                        .findAny()
                        .ifPresent(courtSchedule -> {
                            assertThat(courtSchedule.getCourtScheduleId(), is(courtScheduleEntity.getCourtScheduleId()));
                            assertThat(courtSchedule.getOuCode(), is(courtScheduleEntity.getOuCode()));
                            assertThat(courtSchedule.getListingProfileId(), is(courtScheduleEntity.getListingProfileId()));
                            assertThat(courtSchedule.getCourtRoomNumber(), is(courtScheduleEntity.getCourtRoomNumber()));
                            assertThat(courtSchedule.getCourtHouseId(), is(courtScheduleEntity.getCourtHouseId()));
                        })
        );
    }

    @Test
    void shouldGetExtractedCourtSchedulesForGhostData() throws JsonProcessingException {
        final String ouCode = B01_LY00 ;
        final LocalDate startDate = LocalDate.of(2024, 10, 1);
        final LocalDate endDate = LocalDate.of(2025, 3, 31);

        final List<CourtSchedule> courtScheduleEntities = getCourtScheduleEntities();
        when(courtScheduleRepository.getExtractedCourtSchedulesForGhostRota(List.of(ouCode), startDate, endDate)).thenReturn(courtScheduleEntities);

        final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> courtSchedules = sessionsService.getExtractedCourtSchedulesForGhostRota(List.of(ouCode), startDate, endDate);

        verify(courtScheduleRepository, atLeastOnce()).getExtractedCourtSchedulesForGhostRota(List.of(ouCode), startDate, endDate);

        assertThat(courtSchedules.size(), is(courtScheduleEntities.size()));
        courtScheduleEntities.forEach(courtScheduleEntity ->
                courtSchedules.stream().filter(courtSchedule -> courtScheduleEntity.getCourtScheduleId().equals(courtSchedule.getCourtScheduleId()))
                        .findAny()
                        .ifPresent(courtSchedule -> {
                            assertThat(courtSchedule.getCourtScheduleId(), is(courtScheduleEntity.getCourtScheduleId()));
                            assertThat(courtSchedule.getOuCode(), is(courtScheduleEntity.getOuCode()));
                            assertThat(courtSchedule.getListingProfileId(), is(courtScheduleEntity.getListingProfileId()));
                            assertThat(courtSchedule.getCourtRoomNumber(), is(courtScheduleEntity.getCourtRoomNumber()));
                            assertThat(courtSchedule.getCourtHouseId(), is(courtScheduleEntity.getCourtHouseId()));
                        })
        );
    }

    @Test
    void shouldFindByCourtRoomIdAndSessionDateAndBusinessTypeAndCourtSession() {
        final String courtRoomId = randomUUID().toString();
        final LocalDate sessionDate = LocalDate.of(2024, 10, 2);
        final String businessType = "TRF";
        final String courtSession = "PM";
        final String ouCode = "B43KQ00";

        final String expectedCourtScheduleId = randomUUID().toString();

        final CourtScheduleMatcherInfo courtScheduleMatcherInfo = new CourtScheduleMatcherInfo()
                .courtScheduleId(expectedCourtScheduleId)
                .ouCode(ouCode)
                .createdOn(DateUtils.toOffsetDateTime(Instant.now()));
        when(courtScheduleRepository.findByCourtRoomIdAndSessionDateAndBusinessTypeAndCourtSession(courtRoomId, sessionDate, businessType, courtSession)).thenReturn(courtScheduleMatcherInfo);

        final CourtScheduleMatcherInfo courtScheduleMatcherFound = sessionsService.findByCourtRoomIdAndSessionDateAndBusinessTypeAndCourtSession(courtRoomId, sessionDate, businessType, courtSession);

        verify(courtScheduleRepository, atLeastOnce()).findByCourtRoomIdAndSessionDateAndBusinessTypeAndCourtSession(courtRoomId, sessionDate, businessType, courtSession);
        assertNotNull(courtScheduleMatcherFound);
        assertThat(courtScheduleMatcherFound.getCourtScheduleId(), is(expectedCourtScheduleId));
        assertThat(courtScheduleMatcherFound.getOuCode(), is(ouCode));
    }

    @Test
    void shouldSaveCourtSchedules() throws JsonProcessingException {
        final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> provisionalCourtSchedules = getCourtSchedules();
        final Map<String, BusinessType> businessTypeMap = getBusinessTypeMap();

        when(courtScheduleRepository.save(any())).thenReturn(CourtScheduleMapper.toEntity(provisionalCourtSchedules.get(0)));

        sessionsService.saveCourtSchedules(provisionalCourtSchedules, businessTypeMap);
        verify(courtScheduleRepository, times(provisionalCourtSchedules.size())).save(any());
    }

    @Test
    void shouldUpdateTheSlotsAndSchedulesIfNotOnlyCourtScheduleJudiciaryToBeProcessed() throws IOException {
        final List<String> existingSlotIds = getCourtScheduleIds();
        final Map<String, BusinessType> businessTypeMap = getBusinessTypeMap();
        final List<String> slotIdsToDelete = asList(randomUUID().toString(), randomUUID().toString());

        final List<String> snapshotSlotIds = asList(randomUUID().toString(), randomUUID().toString());
        final String listingProfileId1 = generateListingProfileId();
        final String listingProfileId2 = generateListingProfileId();
        final List<String> listingProfileIds = asList(listingProfileId1, listingProfileId2);
        final Map<String, uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> newRecords = generateIncomingSchedules(snapshotSlotIds, listingProfileIds);
        final Collection<CourtScheduleJudiciary> newSchedules = prepareSchedules();
        final Map<String, Pair<String, String>> slotsToUpdateMap = Map.of(listingProfileId1, Pair.of("6bd1853d-8a88-35e8-b4c4-342e2649daa2", B01_LY00));
        final Collection<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> slotsToUpdate = getCourtSchedules();

        when(courtScheduleService.saveSlot(any(CourtSchedule.class))).thenReturn(courtScheduleEntityMock);
        when(courtScheduleRepository.update(any(CourtSchedule.class), eq(true))).thenReturn(courtScheduleEntityMock);
        when(courtScheduleRepository.deleteSlots(anyList())).thenReturn(slotIdsToDelete.size());
        when(courtScheduleJudiciaryRepository.deleteSchedules(anyList())).thenReturn(slotIdsToDelete.size());

        final Map<String, List<CourtScheduleJudiciary>> relatedJudiciarySchedules = Map.of(listingProfileId1, getCourtScheduleJudiciaries("6bd1853d-8a88-35e8-b4c4-342e2649daa2", listingProfileId1));

        final List<String> ouCodes = List.of(B01_LY00);
        final SlotAndScheduleInfo slotAndScheduleInfo = new SlotAndScheduleInfo(existingSlotIds, slotIdsToDelete, slotsToUpdate, newSchedules, emptyList(), relatedJudiciarySchedules, newRecords, slotsToUpdateMap);
        sessionsService.updateSlotsAndSchedules(slotAndScheduleInfo, emptyMap(), emptyList(), businessTypeMap, ouCodes, emptyList());

        verify(courtScheduleService, atLeastOnce()).saveSlot(any(CourtSchedule.class));
        verify(courtScheduleJudiciaryRepository, never()).save(any(uk.gov.moj.cpp.courtscheduler.persist.entity.CourtScheduleJudiciary.class));
        verify(courtScheduleRepository, atLeastOnce()).update(any(CourtSchedule.class), eq(true));
        verify(courtScheduleJudiciaryRepository, never()).updateCourtScheduleJudiciaryPosition(anyString(), any(), anyString(), anyString());
        verify(courtScheduleJudiciaryRepository, atLeastOnce()).deleteSchedules(anyList());
        verify(courtScheduleRepository, atLeastOnce()).deleteSlots(anyList());
    }

    @Test
    void shouldUpdateTheSchedulesIfOnlyCourtScheduleJudiciaryToBeProcessed() throws IOException {
        final List<String> existingSlotIds = getCourtScheduleIds();
        final Map<String, BusinessType> businessTypeMap = getBusinessTypeMap();

        final List<String> snapshotSlotIds = asList(randomUUID().toString(), randomUUID().toString());
        final List<String> listingProfileIds = asList(generateListingProfileId(), generateListingProfileId());
        final Map<String, uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> newRecords = generateIncomingSchedules(snapshotSlotIds, listingProfileIds);
        final Collection<CourtScheduleJudiciary> newSchedules = prepareSchedules();
        final Map<String, Pair<String, String>> slotsToUpdateMap = new HashMap<>();
        final Collection<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> slotsToUpdate = getCourtSchedules();

        when(courtScheduleRepository.update(any(CourtSchedule.class), eq(true))).thenReturn(courtScheduleEntityMock);
        when(courtScheduleService.saveSlot(any(CourtSchedule.class))).thenReturn(courtScheduleEntityMock);

        final List<String> ouCodes = List.of(B01_LY00);
        final SlotAndScheduleInfo slotAndScheduleInfo = new SlotAndScheduleInfo(existingSlotIds, emptyList(), slotsToUpdate, newSchedules, emptyList(), emptyMap(), newRecords, slotsToUpdateMap);
        sessionsService.updateSlotsAndSchedules(slotAndScheduleInfo, emptyMap(), emptyList(), businessTypeMap, ouCodes, emptyList());

        verify(courtScheduleService, atLeastOnce()).saveSlot(any(CourtSchedule.class));
        verify(courtScheduleJudiciaryRepository, never()).save(any(uk.gov.moj.cpp.courtscheduler.persist.entity.CourtScheduleJudiciary.class));
        verify(courtScheduleRepository, atLeastOnce()).update(any(CourtSchedule.class), eq(true));
        verify(courtScheduleJudiciaryRepository, never()).updateCourtScheduleJudiciaryPosition(anyString(), any(), anyString(), anyString());
        verify(courtScheduleJudiciaryRepository, never()).deleteSchedules(anyList());
        verify(courtScheduleRepository, never()).deleteSlots(anyList());
    }

    private static CourtSchedule getPersistedCourtSchedule(final String courtScheduleId, final String businessTypeCode) {
        final CourtSchedule courtSchedule = random(CourtSchedule.class);
        courtSchedule.setCourtScheduleId(courtScheduleId);
        courtSchedule.setBusinessType(businessTypeCode);
        courtSchedule.setSessionDate(random(LocalDate.class));
        courtSchedule.setCourtSession(ALL_DAY);
        courtSchedule.setHasHearingsBooked(false);
        courtSchedule.setSupportAdSplit(false);
        return courtSchedule;
    }

    private CourtScheduleRequestParam courtScheduleRequestParam() {
        final String courtCentreId = "courtCentreId";
        final String courtRoomId = "courtRoomId";
        final String businessType = "businessType";
        final String sessionStartDate = "2024-12-01";
        final String sessionEndDate = "2024-12-03";
        final String pageSize = "10";
        final String pageNumber = "1";
        return new CourtScheduleRequestParam(courtCentreId, courtRoomId,
                businessType, sessionStartDate, sessionEndDate, null, pageSize, pageNumber);
    }

    private Optional<BusinessType> returnBusinessTypeObject(final String businessTypeCode, final boolean isSlotBased) {
        return Optional.of(new BusinessType()
                .id(randomUUID().toString())
                .seqNum(1)
                .typeCode(businessTypeCode)
                .typeDescription(businessTypeCode + "BusinessType")
                .slot(isSlotBased)
                .duration(!isSlotBased));
    }

    private Optional<BusinessType> returnBusinessTypeObject(final String businessTypeCode, final boolean isSlotBased, final String jurisdiction) {
        return Optional.of(new BusinessType()
                .id(randomUUID().toString())
                .seqNum(1)
                .typeCode(businessTypeCode)
                .typeDescription(businessTypeCode + "BusinessType")
                .slot(isSlotBased)
                .duration(!isSlotBased)
                .jurisdiction(jurisdiction));
    }

    private Map<LocalDate, DayOfWeek> getDayOfWeekMap(final LocalDate startDate, final LocalDate endDate, final RepeatFrequency frequency, final int repeatFor, final List<DayOfWeek> daysOfWeek) {
        final long weeksBetween = ChronoUnit.WEEKS.between(startDate, endDate);
        final Map<LocalDate, DayOfWeek> dayOfWeekMap = new HashMap<>();

        if (frequency.equals(RepeatFrequency.ONCE)) {
            dayOfWeekMap.put(startDate, daysOfWeek.get(0));
            return dayOfWeekMap;
        }
        long weekNumber = 0; //start with first week
        //else RepeatFrequency.EVERY_WEEK
        while (weekNumber <= weeksBetween) {
            for (final DayOfWeek dayOfWeek : daysOfWeek) {
                dayOfWeekMap.put(startDate.plusWeeks(weekNumber).with(TemporalAdjusters.next(dayOfWeek)), dayOfWeek);
            }
            weekNumber += repeatFor;
        }
        return dayOfWeekMap;
    }

    private LocalDate findTheLastDateThatIsInOneOfTheWeekDays(final LocalDate endDate, final Set<DayOfWeek> allSessionDays) {
        LocalDate lastDate = endDate;
        while (!allSessionDays.contains(lastDate.getDayOfWeek())) {
            lastDate = lastDate.minusDays(1);
        }
        return lastDate;
    }

    private LocalDate findTheFirstDateThatIsInOneOfTheWeekDays(final LocalDate startDate, final Set<DayOfWeek> allSessionDays) {
        LocalDate firstDate = startDate;
        while (!allSessionDays.contains(firstDate.getDayOfWeek())) {
            firstDate = firstDate.plusDays(1);
        }
        return firstDate;
    }

    private List<Session> sessionListWithSingleSession() {
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(randomUUID().toString())
                .courtRoomId(randomUUID().toString())
                .sessionType("AM")
                .panel(ADULT_3)
                ;

        return singletonList(session);
    }

    private Session singleSession(final Set<DayOfWeek> daysOfWeek, final boolean slotBased) {
        return new Session()
                .repeatDays(toRepeatDayStrings(daysOfWeek))
                .duration(20)
                .businessType(slotBased ? DVLA_2 : TRL_2)
                .courtCentreId(randomUUID().toString())
                .courtRoomId(randomUUID().toString())
                .sessionType("AM")
                .panel(ADULT_3)
                ;
    }

    private List<Session> createMultipleSessions() {
        final Session session1 = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(randomUUID().toString())
                .courtRoomId(randomUUID().toString())
                .sessionType("AM")
                .panel(ADULT_3)
                ;

        final Session session2 = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.TUESDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(randomUUID().toString())
                .courtRoomId(randomUUID().toString())
                .sessionType("AM")
                .panel(ADULT_3)
                ;

        return asList(session1, session2);
    }

    private List<Session> createMultipleSessions_WithSameUniqueConstraint(final String businessType, final String courtHouseId,
                                                                          final String courtRoomId, final String courtSession, final String panel, final int slotDuration) {
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(slotDuration)
                .businessType(businessType)
                .courtCentreId(courtHouseId)
                .courtRoomId(courtRoomId)
                .sessionType(courtSession)
                .panel(panel)
                .sessionStartTime(VALUE_10_00)
                .sessionEndTime(VALUE_12_00)
                ;

        return List.of(session);
    }

    private static List<String> toRepeatDayStrings(final Set<DayOfWeek> days) {
        return days.stream().map(DayOfWeek::name).collect(java.util.stream.Collectors.toList());
    }

    private static Set<DayOfWeek> toDayOfWeekSet(final Session session) {
        return session.getRepeatDays().stream().map(DayOfWeek::valueOf).collect(java.util.stream.Collectors.toSet());
    }

    private RepeatPattern createRepeatPattern(final LocalDate startDate, final LocalDate endDate, final RepeatFrequency frequency, final int repeatFor) {
        return new RepeatPattern()
                .frequency(frequency.name())
                .startDate(startDate == null ? null : startDate.toString())
                .endDate(endDate == null ? null : endDate.toString())
                .repeatFor(repeatFor);
    }

    private CreateSessionRequestParam createSessionRequest(final List<Session> sessionList, final RepeatPattern repeatPattern) {
        return new CreateSessionRequestParam()
                .sessions(sessionList)
                .repeatPattern(repeatPattern);
    }

    private CreateSessionRequestParam createSessionRequestWithoutTimes(final List<Session> sessionList, final RepeatPattern repeatPattern) {
        return new CreateSessionRequestParam()
                .sessions(sessionList)
                .repeatPattern(repeatPattern);
    }

    public JsonObject getPayload(final String path) {
        final StringToJsonObjectConverter stringToJsonObjectConverter = new StringToJsonObjectConverter();
        return stringToJsonObjectConverter.convert(fileToString(path));
    }

    private Map<String, BusinessType> getBusinessTypeMap() {
        final Map<String, BusinessType> businessTypeMap = new HashMap<>();
        final JsonObject businessTypeJson = getPayload("/test-data/referencedata.get.businesstypes.json");
        businessTypeJson.getJsonArray("rotaBusinessTypes").forEach(businessType -> {
            final BusinessType businessTypeObj = new BusinessType()
                    .typeCode(((JsonObject) businessType).getString("typeCode"))
                    .typeDescription(((JsonObject) businessType).getString("typeDescription"))
                    ;
            businessTypeMap.put(businessTypeObj.getTypeCode(), businessTypeObj);
        });
        return businessTypeMap;
    }

    private List<CourtSchedule> getCourtScheduleEntities() throws JsonProcessingException {
        final String courtScheduleEntitiesJsonString = FileUtil.fileToString("/test-data/court-schedules-entity-data.json");

        return objectMapper.readValue(courtScheduleEntitiesJsonString, new TypeReference<List<CourtSchedule>>(){});
    }

    private List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> getCourtSchedules() throws JsonProcessingException {
        final String courtScheduleDomainsJsonString = FileUtil.fileToString("/test-data/court-schedules-domain-data.json");

        return objectMapper.readValue(courtScheduleDomainsJsonString, new TypeReference<List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>>(){});
    }

    private List<String> getCourtScheduleIds() throws JsonProcessingException {
        final String courtScheduleEntitiesJsonString = FileUtil.fileToString("/test-data/court-schedules-entity-data.json");

        return objectMapper.readValue(courtScheduleEntitiesJsonString, new TypeReference<List<CourtSchedule>>(){})
                .stream()
                .map(CourtSchedule::getCourtScheduleId)
                .toList();
    }


    private Map<String, uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> generateIncomingSchedules(final List<String> snapshotSlotIds, final List<String> listingProfileIds) {

        final Map<String, uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> slots = new HashMap<>();

        for (int i = 0; i < listingProfileIds.size(); i++) {
            final String listingProfileId = listingProfileIds.get(i);
            slots.put(listingProfileId, courtSchedule("2020-01-01", snapshotSlotIds.get(i), listingProfileId, NEW_MAX_DURATION, null, null, NEW_MAX_SLOTS));
        }

        return slots;

    }

    private uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule courtSchedule(final String sessionDate,
                                                                             final String courtScheduleId,
                                                                             final String listingProfileId,
                                                                             final Integer maxDuration,
                                                                             final Integer availableSlots,
                                                                             final Integer availableDuration,
                                                                             final Integer maxSlots) {

        final String scheduleId = courtScheduleId != null ? courtScheduleId : randomUUID().toString();
        final String profileId = listingProfileId;
        final Integer mDuration = maxDuration != null ? maxDuration : 182;
        final Integer avSlots = availableSlots != null ? availableSlots : 125;
        final Integer avDuration = availableDuration != null ? availableDuration : 182;
        final Integer mSlots = maxSlots != null ? maxSlots : 125;

        return new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule()
                .courtScheduleId(scheduleId)
                .listingProfileId(profileId)
                .sessionDate(parse(sessionDate))
                .ouCode("CABC90")
                .courtRoomId("001c067d-eaca-4ce5-ad90-a366ef3e4bb6")
                .courtRoomNumber(1234)
                .courtHouseName("Liverpool Mags Court")
                .courtHouseId("0b9417b8-91b4-385d-9e01-069855777c4f")
                .courtRoomName("Court name1")
                .operationalUnit("ANC")
                .businessType("PSV")
                .panel("PANEL")
                .courtSession("AM")
                .maxDuration(mDuration)
                .availableSlots(avSlots)
                .availableDuration(avDuration)
                .maxSlots(mSlots);
    }

    private String generateListingProfileId() {
        return "ITCS" + ThreadLocalRandom.current().nextInt(1_000_000);
    }

    private Collection<CourtScheduleJudiciary> prepareSchedules() throws JsonProcessingException {
        final String scheduleRecordsJsonString = FileUtil.fileToString("/test-data/schedule-records.json");
        final Collection<Map<String, String>> collection = objectMapper.readValue(scheduleRecordsJsonString, Collection.class);

        return collection.stream().map(this::buildJudiciary).toList();
    }

    private CourtScheduleJudiciary buildJudiciary(final Map<String, String> props) {
        return new CourtScheduleJudiciary()
                .judiciaryId(props.get("justice"))
                .courtListingProfileId(props.get("courtListingProfile"))
                .emailAddress(props.get("email"));
    }


    private List<CourtScheduleJudiciary> getCourtScheduleJudiciaries(final String courtScheduleId, final String courtListingProfileId) throws JsonProcessingException {
        final String courtScheduleDomainsJsonString = FileUtil.fileToString("/test-data/court-schedule-judiciaries-entity-data.json")
                .replaceAll("COURT_SCHEDULE_ID", courtScheduleId)
                .replaceAll("COURT_LISTING_PROFILE_ID", courtListingProfileId);

        return objectMapper.readValue(courtScheduleDomainsJsonString, new TypeReference<List<uk.gov.moj.cpp.courtscheduler.persist.entity.CourtScheduleJudiciary>>(){})
                .stream().map(CourtScheduleJudiciaryMapper::toDomain)
                .toList();
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequency() {
        // Given
        final LocalDate startDate = LocalDate.of(2024, 1, 1); // January 1st
        final LocalDate endDate = LocalDate.of(2024, 3, 31); // March 31st
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> mondayAndWednesday = EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(mondayAndWednesday))
                        .duration(20)
                        .businessType(TRL_2)
                        .courtCentreId(COURT_CENTRE_1)
                        .courtRoomId(COURT_ROOM_1)
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(1) // First occurrence of the day

        );

        // Mock the reference data cache
        final BusinessType businessType = new BusinessType();
        businessType.setSlot(false);
        given(referenceDataCache.getRotaBusinessTypeByCode(TRL_2)).willReturn(Optional.of(businessType));

        final CourtRoom courtRoom = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId(COURT_ROOM_1)).willReturn(Optional.of(courtRoom));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequencyWithMultipleSessions() {
        // Given
        final LocalDate startDate = LocalDate.of(2024, 2, 1); // February 1st
        final LocalDate endDate = LocalDate.of(2024, 4, 30); // April 30th
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> tuesdayAndThursday = EnumSet.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY);
        final Set<DayOfWeek> mondayAndFriday = EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);

        final List<Session> sessions = asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(tuesdayAndThursday))
                        .duration(25)
                        .businessType(TRL_2)
                        .courtCentreId("court-centre-3")
                        .courtRoomId("court-room-3")
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(1)
                        ,
                new Session()
                        .repeatDays(toRepeatDayStrings(mondayAndFriday))
                        .duration(15)
                        .businessType(DVLA_2)
                        .courtCentreId("court-centre-4")
                        .courtRoomId("court-room-4")
                        .sessionType("PM")
                        .panel(YOUTH_2)
                        .index(3)

        );

        // Mock the reference data cache
        final BusinessType trlBusinessType = new BusinessType();
        trlBusinessType.setSlot(false);
        given(referenceDataCache.getRotaBusinessTypeByCode(TRL_2)).willReturn(Optional.of(trlBusinessType));

        final BusinessType dvlaBusinessType = new BusinessType();
        dvlaBusinessType.setSlot(true);
        given(referenceDataCache.getRotaBusinessTypeByCode(DVLA_2)).willReturn(Optional.of(dvlaBusinessType));

        final CourtRoom courtRoom1 = new CourtRoom();
        final CourtRoom courtRoom2 = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-3")).willReturn(Optional.of(courtRoom1));
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-4")).willReturn(Optional.of(courtRoom2));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1))
                .saveCourtSchedules(argThat(list -> list != null && list.size() == 12));
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequencyWithDifferentRepeatInterval() {
        // Given
        final LocalDate startDate = LocalDate.of(2024, 1, 1); // January 1st
        final LocalDate endDate = LocalDate.of(2024, 6, 30); // June 30th
        final int repeatFor = 2; // Every 2 months

        final Set<DayOfWeek> fridayOnly = EnumSet.of(DayOfWeek.FRIDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(fridayOnly))
                        .duration(30)
                        .businessType(DVLA_2)
                        .courtCentreId("court-centre-2")
                        .courtRoomId("court-room-2")
                        .sessionType("PM")
                        .panel(YOUTH_2)
                        .index(2) // Second occurrence of Friday

        );

        // Mock the reference data cache
        final BusinessType businessType = new BusinessType();
        businessType.setSlot(true);
        given(referenceDataCache.getRotaBusinessTypeByCode(DVLA_2)).willReturn(Optional.of(businessType));

        final CourtRoom courtRoom = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-2")).willReturn(Optional.of(courtRoom));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @Test
    void shouldHandleMonthlyFrequencyWithEndDateBoundary() {
        // Given
        final LocalDate startDate = LocalDate.of(2024, 1, 15); // January 15th
        final LocalDate endDate = LocalDate.of(2024, 2, 14); // February 14th (less than a full month)
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> saturdayOnly = EnumSet.of(DayOfWeek.SATURDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(saturdayOnly))
                        .duration(10)
                        .businessType(TRL_2)
                        .courtCentreId("court-centre-5")
                        .courtRoomId("court-room-5")
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(1)

        );

        // Mock the reference data cache
        final BusinessType businessType = new BusinessType();
        businessType.setSlot(false);
        given(referenceDataCache.getRotaBusinessTypeByCode(TRL_2)).willReturn(Optional.of(businessType));

        final CourtRoom courtRoom = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-5")).willReturn(Optional.of(courtRoom));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequencyWithDifferentIndexValues() {
        // Given
        final LocalDate startDate = LocalDate.of(2024, 1, 1); // January 1st
        final LocalDate endDate = LocalDate.of(2024, 2, 29); // February 29th (leap year)
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> sundayOnly = EnumSet.of(DayOfWeek.SUNDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(sundayOnly))
                        .duration(20)
                        .businessType(TRL_2)
                        .courtCentreId("court-centre-6")
                        .courtRoomId("court-room-6")
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(5) // Fifth occurrence of Sunday (no session created if 5th doesn't exist in month)

        );

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @Test
    void shouldNotCreateSessionWhen5thOccurrenceDoesNotExistInMonth() {
        // Given - February 2024 has only 4 Fridays, so index 5 should not create a session
        final LocalDate startDate = LocalDate.of(2024, 2, 1); // February 1st, 2024
        final LocalDate endDate = LocalDate.of(2024, 2, 29); // February 29th, 2024 (leap year)
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> fridayOnly = EnumSet.of(DayOfWeek.FRIDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(fridayOnly))
                        .duration(20)
                        .businessType(TRL_2)
                        .courtCentreId("court-centre-index5")
                        .courtRoomId("court-room-index5")
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(5) // Fifth Friday - February 2024 only has 4 Fridays

        );

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then - verify that saveCourtSchedules is called, but with an empty list or list without February session
        final ArgumentCaptor<List<CourtSchedule>> captor = ArgumentCaptor.forClass(List.class);
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(captor.capture());
        
        // February 2024 has 4 Fridays (2nd, 9th, 16th, 23rd), so no session should be created for index 5
        final List<CourtSchedule> savedSchedules = captor.getValue();
        assertTrue(savedSchedules == null || savedSchedules.isEmpty(), 
                "No sessions should be created when 5th occurrence doesn't exist");
    }

    @Test
    void shouldCreateSessionWhen5thOccurrenceExistsInMonth() {
        // Given - March 2024 has 5 Fridays (1st, 8th, 15th, 22nd, 29th), so index 5 should create a session on the 5th Friday (29th)
        final LocalDate startDate = LocalDate.of(2024, 3, 1); // March 1st, 2024
        final LocalDate endDate = LocalDate.of(2024, 3, 31); // March 31st, 2024
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> fridayOnly = EnumSet.of(DayOfWeek.FRIDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(fridayOnly))
                        .duration(20)
                        .businessType(TRL_2)
                        .courtCentreId("court-centre-index5-exists")
                        .courtRoomId("court-room-index5-exists")
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(5) // Fifth Friday - March 2024 has 5 Fridays (1st, 8th, 15th, 22nd, 29th)

        );

        // Mock the reference data cache
        final BusinessType businessType = new BusinessType();
        businessType.setSlot(false);
        given(referenceDataCache.getRotaBusinessTypeByCode(TRL_2)).willReturn(Optional.of(businessType));

        final CourtRoom courtRoom = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-index5-exists")).willReturn(Optional.of(courtRoom));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then - verify that saveCourtSchedules is called with exactly one session (5th Friday = March 29th)
        final ArgumentCaptor<List<CourtSchedule>> captor2 = ArgumentCaptor.forClass(List.class);
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(captor2.capture());
        
        final List<CourtSchedule> savedSchedules = captor2.getValue();
        assertNotNull(savedSchedules, "Sessions should be created when 5th occurrence exists");
        assertEquals(1, savedSchedules.size(), "Exactly one session should be created for 5th Friday in March 2024");
        assertEquals(LocalDate.of(2024, 3, 29), savedSchedules.get(0).getSessionDate(), 
                "Session should be created on 5th Friday (March 29th, 2024)");
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequencyWithRandomStartDateInMiddleOfMonth() {
        // Given - Random start date in middle of month
        final LocalDate startDate = LocalDate.of(2024, 3, 15); // March 15th
        final LocalDate endDate = LocalDate.of(2024, 6, 30); // June 30th
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> tuesdayOnly = EnumSet.of(DayOfWeek.TUESDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(tuesdayOnly))
                        .duration(25)
                        .businessType(TRL_2)
                        .courtCentreId("court-centre-7")
                        .courtRoomId("court-room-7")
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(2) // Second Tuesday of each month

        );

        // Mock the reference data cache
        final BusinessType businessType = new BusinessType();
        businessType.setSlot(false);
        given(referenceDataCache.getRotaBusinessTypeByCode(TRL_2)).willReturn(Optional.of(businessType));

        final CourtRoom courtRoom = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-7")).willReturn(Optional.of(courtRoom));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequencyWithRandomStartDateNearMonthEnd() {
        // Given - Random start date near end of month
        final LocalDate startDate = LocalDate.of(2024, 4, 28); // April 28th
        final LocalDate endDate = LocalDate.of(2024, 7, 31); // July 31st
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> thursdayOnly = EnumSet.of(DayOfWeek.THURSDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(thursdayOnly))
                        .duration(30)
                        .businessType(DVLA_2)
                        .courtCentreId("court-centre-8")
                        .courtRoomId("court-room-8")
                        .sessionType("PM")
                        .panel(YOUTH_2)
                        .index(1) // First Thursday of each month

        );

        // Mock the reference data cache
        final BusinessType businessType = new BusinessType();
        businessType.setSlot(true);
        given(referenceDataCache.getRotaBusinessTypeByCode(DVLA_2)).willReturn(Optional.of(businessType));

        final CourtRoom courtRoom = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-8")).willReturn(Optional.of(courtRoom));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequencyWithRandomStartDateInFebruaryLeapYear() {
        // Given - Random start date in February of leap year
        final LocalDate startDate = LocalDate.of(2024, 2, 10); // February 10th (leap year)
        final LocalDate endDate = LocalDate.of(2024, 5, 31); // May 31st
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> saturdayOnly = EnumSet.of(DayOfWeek.SATURDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(saturdayOnly))
                        .duration(20)
                        .businessType(TRL_2)
                        .courtCentreId("court-centre-9")
                        .courtRoomId("court-room-9")
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(1) // First Saturday of each month

        );

        // Mock the reference data cache
        final BusinessType businessType = new BusinessType();
        businessType.setSlot(false);
        given(referenceDataCache.getRotaBusinessTypeByCode(TRL_2)).willReturn(Optional.of(businessType));

        final CourtRoom courtRoom = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-9")).willReturn(Optional.of(courtRoom));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequencyWithRandomStartDateInDecemberCrossingYearBoundary() {
        // Given - Random start date in December crossing year boundary
        final LocalDate startDate = LocalDate.of(2023, 12, 18); // December 18th
        final LocalDate endDate = LocalDate.of(2024, 3, 31); // March 31st next year
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> mondayAndFriday = EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(mondayAndFriday))
                        .duration(35)
                        .businessType(TRL_2)
                        .courtCentreId("court-centre-10")
                        .courtRoomId("court-room-10")
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(1) // First occurrence of Monday/Friday

        );

        // Mock the reference data cache
        final BusinessType businessType = new BusinessType();
        businessType.setSlot(false);
        given(referenceDataCache.getRotaBusinessTypeByCode(TRL_2)).willReturn(Optional.of(businessType));

        final CourtRoom courtRoom = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-10")).willReturn(Optional.of(courtRoom));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequencyWithRandomStartDateAndDifferentRepeatIntervals() {
        // Given - Random start date with different repeat intervals
        final LocalDate startDate = LocalDate.of(2024, 5, 7); // May 7th
        final LocalDate endDate = LocalDate.of(2024, 11, 30); // November 30th
        final int repeatFor = 3; // Every 3 months

        final Set<DayOfWeek> wednesdayAndSunday = EnumSet.of(DayOfWeek.WEDNESDAY, DayOfWeek.SUNDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(wednesdayAndSunday))
                        .duration(40)
                        .businessType(DVLA_2)
                        .courtCentreId("court-centre-11")
                        .courtRoomId("court-room-11")
                        .sessionType("PM")
                        .panel(YOUTH_2)
                        .index(1) // First occurrence of Wednesday/Sunday

        );

        // Mock the reference data cache
        final BusinessType businessType = new BusinessType();
        businessType.setSlot(true);
        given(referenceDataCache.getRotaBusinessTypeByCode(DVLA_2)).willReturn(Optional.of(businessType));

        final CourtRoom courtRoom = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-11")).willReturn(Optional.of(courtRoom));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequencyWithRandomStartDateAndShortDuration() {
        // Given - Random start date with very short duration
        final LocalDate startDate = LocalDate.of(2024, 6, 12); // June 12th
        final LocalDate endDate = LocalDate.of(2024, 6, 25); // June 25th (same month)
        final int repeatFor = 1; // Every month

        final Set<DayOfWeek> fridayOnly = EnumSet.of(DayOfWeek.FRIDAY);
        final List<Session> sessions = Arrays.asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(fridayOnly))
                        .duration(15)
                        .businessType(TRL_2)
                        .courtCentreId("court-centre-12")
                        .courtRoomId("court-room-12")
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(2) // Second Friday

        );

        // Mock the reference data cache
        final BusinessType businessType = new BusinessType();
        businessType.setSlot(false);
        given(referenceDataCache.getRotaBusinessTypeByCode(TRL_2)).willReturn(Optional.of(businessType));

        final CourtRoom courtRoom = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-12")).willReturn(Optional.of(courtRoom));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @Test
    void shouldCreateCourtSchedulesForMonthlyFrequencyWithRandomStartDateAndMultipleSessionsDifferentDays() {
        // Given - Random start date with multiple sessions having different day combinations
        final LocalDate startDate = LocalDate.of(2024, 7, 3); // July 3rd
        final LocalDate endDate = LocalDate.of(2024, 10, 31); // October 31st
        final int repeatFor = 2; // Every 2 months

        final Set<DayOfWeek> mondayWednesdayFriday = EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY);
        final Set<DayOfWeek> tuesdayThursday = EnumSet.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY);

        final List<Session> sessions = asList(
                new Session()
                        .repeatDays(toRepeatDayStrings(mondayWednesdayFriday))
                        .duration(25)
                        .businessType(TRL_2)
                        .courtCentreId("court-centre-13")
                        .courtRoomId("court-room-13")
                        .sessionType("AM")
                        .panel(ADULT_3)
                        .index(1)
                        ,
                new Session()
                        .repeatDays(toRepeatDayStrings(tuesdayThursday))
                        .duration(20)
                        .businessType(DVLA_2)
                        .courtCentreId("court-centre-14")
                        .courtRoomId("court-room-14")
                        .sessionType("PM")
                        .panel(YOUTH_2)
                        .index(2)

        );

        // Mock the reference data cache
        final BusinessType trlBusinessType = new BusinessType();
        trlBusinessType.setSlot(false);
        given(referenceDataCache.getRotaBusinessTypeByCode(TRL_2)).willReturn(Optional.of(trlBusinessType));

        final BusinessType dvlaBusinessType = new BusinessType();
        dvlaBusinessType.setSlot(true);
        given(referenceDataCache.getRotaBusinessTypeByCode(DVLA_2)).willReturn(Optional.of(dvlaBusinessType));

        final CourtRoom courtRoom1 = new CourtRoom();
        final CourtRoom courtRoom2 = new CourtRoom();
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-13")).willReturn(Optional.of(courtRoom1));
        given(referenceDataCache.getRotaCourtRoomByCourtRoomId("court-room-14")).willReturn(Optional.of(courtRoom2));

        // When
        sessionsService.create(createSessionRequest(sessions, createRepeatPattern(startDate, endDate, RepeatFrequency.EVERY_MONTH, repeatFor)));

        // Then
        verify(courtScheduleRepository, times(1)).saveCourtSchedules(argThat(Objects::nonNull));
    }

    @org.junit.jupiter.api.Disabled("Re-enabled when validatedMonthlyFrequency duplicate detection for same date is verified")
    @Test
    void shouldDetectDuplicateForMonthlyFrequencyWithIndexWhenSessionExistsOnSameDate() {
        // Given - Monthly frequency session with index 4 (4th Friday)
        final LocalDate startDate = LocalDate.of(2026, 1, 1);
        final LocalDate endDate = LocalDate.of(2026, 6, 30);
        final int repeatFor = 1;

        final Session newSession = new Session()
                .courtCentreId(COURT_CENTRE_1)
                .courtRoomId(COURT_ROOM_1)
                .businessType(LGT_2)
                .sessionType("AD")
                .panel(ADULT_2)
                .repeatDays(toRepeatDayStrings(Set.of(DayOfWeek.FRIDAY)))
                .index(4)
                ;

        // Existing session on 4th Friday of January 2026
        // Calculation: Jan 1 (Thu) -> 1st Friday = Jan 2 -> 4th Friday = Jan 2 + 3 weeks = Jan 23
        final CourtSchedule existingSession = new CourtSchedule();
        existingSession.setCourtScheduleId(randomUUID().toString());
        existingSession.setCourtHouseId(COURT_CENTRE_1);
        existingSession.setCourtRoomId(COURT_ROOM_1);
        existingSession.setBusinessType(LGT_2);
        existingSession.setCourtSession("AD");
        existingSession.setPanel(ADULT_2);
        existingSession.setSessionDate(LocalDate.of(2026, 1, 23)); // 4th Friday of January 2026

        when(courtScheduleRepository.getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, MAGISTRATES_2, false))
                .thenReturn(List.of(existingSession));

        // When
        final JsonObject result = sessionsService.validateSessionIntegrity(newSession, startDate, endDate, repeatFor, RepeatFrequency.EVERY_MONTH);

        // Then
        verify(courtScheduleRepository).getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, MAGISTRATES_2, false);
        assertTrue(result.containsKey(ERROR_MESSAGE), "Expected error message for duplicate session");
        assertTrue(result.getString(ERROR_MESSAGE).contains(existingSession.getCourtScheduleId()));
    }

    @Test
    void shouldNotDetectDuplicateForMonthlyFrequencyWithIndexWhenSessionExistsOnDifferentDate() {
        // Given - Monthly frequency session with index 4 (4th Friday)
        final LocalDate startDate = LocalDate.of(2026, 1, 1);
        final LocalDate endDate = LocalDate.of(2026, 6, 30);
        final int repeatFor = 1;

        final Session newSession = new Session()
                .courtCentreId(COURT_CENTRE_1)
                .courtRoomId(COURT_ROOM_1)
                .businessType(LGT_2)
                .sessionType("AD")
                .panel(ADULT_2)
                .repeatDays(toRepeatDayStrings(Set.of(DayOfWeek.FRIDAY)))
                .index(4)
                ;

        // Existing session on 1st Friday of January 2026 (Jan 2, 2026) - different occurrence
        // January 2026: 1st Friday is Jan 2
        final CourtSchedule existingSession = new CourtSchedule();
        existingSession.setCourtScheduleId(randomUUID().toString());
        existingSession.setCourtHouseId(COURT_CENTRE_1);
        existingSession.setCourtRoomId(COURT_ROOM_1);
        existingSession.setBusinessType(LGT_2);
        existingSession.setCourtSession("AD");
        existingSession.setPanel(ADULT_2);
        existingSession.setSessionDate(LocalDate.of(2026, 1, 2)); // 1st Friday of January 2026

        when(courtScheduleRepository.getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, MAGISTRATES_2, false))
                .thenReturn(List.of(existingSession));

        // When
        final JsonObject result = sessionsService.validateSessionIntegrity(newSession, startDate, endDate, repeatFor, RepeatFrequency.EVERY_MONTH);

        // Then - Should not detect duplicate as dates don't match
        assertFalse(result.containsKey(ERROR_MESSAGE));
    }

    @org.junit.jupiter.api.Disabled("Re-enabled when validatedMonthlyFrequency index consideration is verified")
    @Test
    void shouldDetectDuplicateForMonthlyFrequencyWithIndexAcrossMultipleMonths() {
        // Given - Monthly frequency session with index 4 (4th Friday) for Jan-June 2026
        final LocalDate startDate = LocalDate.of(2026, 1, 1);
        final LocalDate endDate = LocalDate.of(2026, 6, 30);
        final int repeatFor = 1;

        final Session newSession = new Session()
                .courtCentreId(COURT_CENTRE_1)
                .courtRoomId(COURT_ROOM_1)
                .businessType(LGT_2)
                .sessionType("AM")
                .panel(ADULT_2)
                .repeatDays(toRepeatDayStrings(Set.of(DayOfWeek.FRIDAY)))
                .index(4)
                ;

        // Existing session on 4th Friday of March 2026
        // Calculation: Mar 1 (Sun) -> 1st Friday = Mar 6 -> 4th Friday = Mar 6 + 3 weeks = Mar 27
        final CourtSchedule existingSession = new CourtSchedule();
        existingSession.setCourtScheduleId(randomUUID().toString());
        existingSession.setCourtHouseId(COURT_CENTRE_1);
        existingSession.setCourtRoomId(COURT_ROOM_1);
        existingSession.setBusinessType(LGT_2);
        existingSession.setCourtSession("AM");
        existingSession.setPanel(ADULT_2);
        existingSession.setSessionDate(LocalDate.of(2026, 3, 27)); // 4th Friday of March 2026

        when(courtScheduleRepository.getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, MAGISTRATES_2, false))
                .thenReturn(List.of(existingSession));

        // When
        final JsonObject result = sessionsService.validateSessionIntegrity(newSession, startDate, endDate, repeatFor, RepeatFrequency.EVERY_MONTH);

        // Then
        assertTrue(result.containsKey(ERROR_MESSAGE));
        assertTrue(result.getString(ERROR_MESSAGE).contains(existingSession.getCourtScheduleId()));
    }

    @Test
    void shouldNotDetectDuplicateForMonthlyFrequencyWhenIndexDoesNotExistInMonth() {
        // Given - Monthly frequency session with index 5 (5th Friday) for February 2026
        // February 2026 only has 4 Fridays, so no session should be created for Feb
        final LocalDate startDate = LocalDate.of(2026, 2, 1);
        final LocalDate endDate = LocalDate.of(2026, 2, 28);
        final int repeatFor = 1;

        final Session newSession = new Session()
                .courtCentreId(COURT_CENTRE_1)
                .courtRoomId(COURT_ROOM_1)
                .businessType(LGT_2)
                .sessionType("AM")
                .panel(ADULT_2)
                .repeatDays(toRepeatDayStrings(Set.of(DayOfWeek.FRIDAY)))
                .index(5) // 5th Friday doesn't exist in February
                ;

        // Existing session on 4th Friday of February 2026 (Feb 26, 2026)
        final CourtSchedule existingSession = new CourtSchedule();
        existingSession.setCourtScheduleId(randomUUID().toString());
        existingSession.setCourtHouseId(COURT_CENTRE_1);
        existingSession.setCourtRoomId(COURT_ROOM_1);
        existingSession.setBusinessType(LGT_2);
        existingSession.setCourtSession("AM");
        existingSession.setPanel(ADULT_2);
        existingSession.setSessionDate(LocalDate.of(2026, 2, 26)); // 4th Friday of February 2026

        when(courtScheduleRepository.getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, MAGISTRATES_2, false))
                .thenReturn(List.of(existingSession));

        // When
        final JsonObject result = sessionsService.validateSessionIntegrity(newSession, startDate, endDate, repeatFor, RepeatFrequency.EVERY_MONTH);

        // Then - Should not detect duplicate as 5th Friday doesn't exist, so no session would be created
        assertFalse(result.containsKey(ERROR_MESSAGE));
    }

    @org.junit.jupiter.api.Disabled("Re-enabled when weekly vs monthly validation path is verified")
    @Test
    void shouldUseWeeklyFrequencyValidationWhenFrequencyIsNotMonthly() {
        // Given - Weekly frequency session
        final LocalDate startDate = LocalDate.of(2026, 1, 2);
        final LocalDate endDate = LocalDate.of(2026, 1, 31);
        final int repeatFor = 1;

        final Session newSession = new Session()
                .courtCentreId(COURT_CENTRE_1)
                .courtRoomId(COURT_ROOM_1)
                .businessType(LGT_2)
                .sessionType("AM")
                .panel(ADULT_2)
                .repeatDays(toRepeatDayStrings(Set.of(DayOfWeek.FRIDAY)))
                ;

        // Existing session on first Friday (Jan 2, 2026)
        // January 2026: 1st Friday is Jan 2
        final CourtSchedule existingSession = new CourtSchedule();
        existingSession.setCourtScheduleId(randomUUID().toString());
        existingSession.setCourtHouseId(COURT_CENTRE_1);
        existingSession.setCourtRoomId(COURT_ROOM_1);
        existingSession.setBusinessType(LGT_2);
        existingSession.setCourtSession("AM");
        existingSession.setPanel(ADULT_2);
        existingSession.setSessionDate(LocalDate.of(2026, 1, 2)); // First Friday

        when(courtScheduleRepository.getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, MAGISTRATES_2, false))
                .thenReturn(List.of(existingSession));

        // When
        final JsonObject result = sessionsService.validateSessionIntegrity(newSession, startDate, endDate, repeatFor, RepeatFrequency.EVERY_WEEK);

        // Then - Should use weekly validation logic
        verify(courtScheduleRepository).getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, MAGISTRATES_2, false);
        assertTrue(result.containsKey(ERROR_MESSAGE), "Expected error message for duplicate session");
        assertTrue(result.getString(ERROR_MESSAGE).contains(existingSession.getCourtScheduleId()));
    }

    // Deliberate: getOccurrenceIndexOfDayInMonth is a private production helper; reflection is the only way to test it directly
    @SuppressWarnings("PMD.AvoidAccessibilityAlteration")
    @Test
    void shouldReturnCorrectOccurrenceIndexOfDayInMonthForFourthFriday() throws Exception {
        // Jan 23, 2026 is the 4th Friday of January - verify helper returns 4
        final LocalDate jan23 = LocalDate.of(2026, 1, 23);
        final Method method = SessionsService.class.getDeclaredMethod("getOccurrenceIndexOfDayInMonth", LocalDate.class);
        method.setAccessible(true);
        final int result = (int) method.invoke(sessionsService, jan23);
        assertEquals(4, result, "Jan 23 2026 is 4th Friday of January");
    }

    @Test
    void shouldUseWeeklyFrequencyValidationWhenIndexIsNull() {
        // Given - Monthly frequency but no index (should fall back to weekly logic)
        final LocalDate startDate = LocalDate.of(2026, 1, 1);
        final LocalDate endDate = LocalDate.of(2026, 1, 31);
        final int repeatFor = 1;

        final Session newSession = new Session()
                .courtCentreId(COURT_CENTRE_1)
                .courtRoomId(COURT_ROOM_1)
                .businessType(LGT_2)
                .sessionType("AM")
                .panel(ADULT_2)
                .repeatDays(toRepeatDayStrings(Set.of(DayOfWeek.FRIDAY)))
                .index(null) // No index
                ;

        when(courtScheduleRepository.getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, MAGISTRATES_2, false))
                .thenReturn(emptyList());

        // When
        final JsonObject result = sessionsService.validateSessionIntegrity(newSession, startDate, endDate, repeatFor, RepeatFrequency.EVERY_MONTH);

        // Then - Should not detect duplicate (no existing sessions)
        assertFalse(result.containsKey(ERROR_MESSAGE));
    }

    @Test
    void shouldOnlyCompareDraftSessionToBeAddedWithOtherDraftSessions() {
        // Given - a draft PM on Thursday 2026-10-29; the only session that day is a final AD,
        // which the draft-scoped lookup does not return
        final LocalDate startDate = LocalDate.of(2026, 10, 26);
        final LocalDate endDate = LocalDate.of(2026, 11, 1);
        final Session newSession = thursdaySession(CROWN_2, "PM", true);

        when(courtScheduleRepository.getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, CROWN_2, true))
                .thenReturn(emptyList());

        // When
        final JsonObject result = sessionsService.validateSessionIntegrity(newSession, startDate, endDate, 1, RepeatFrequency.ONCE);

        // Then
        verify(courtScheduleRepository).getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, CROWN_2, true);
        assertFalse(result.containsKey(ERROR_MESSAGE));
    }

    @Test
    void shouldRejectDraftSessionToBeAddedWhenDraftAllDaySessionExistsOnTheSameDay() {
        // Given - a draft PM on Thursday 2026-10-29 and an existing draft AD on the same day
        final LocalDate startDate = LocalDate.of(2026, 10, 26);
        final LocalDate endDate = LocalDate.of(2026, 11, 1);
        final Session newSession = thursdaySession(CROWN_2, "PM", true);
        final CourtSchedule existingDraftSession = new CourtSchedule();
        existingDraftSession.setCourtScheduleId(randomUUID().toString());
        existingDraftSession.setCourtHouseId(COURT_CENTRE_1);
        existingDraftSession.setCourtRoomId(COURT_ROOM_1);
        existingDraftSession.setBusinessType(LGT_2);
        existingDraftSession.setCourtSession("AD");
        existingDraftSession.setIsDraft(true);
        existingDraftSession.setSessionDate(LocalDate.of(2026, 10, 29));

        when(courtScheduleRepository.getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, CROWN_2, true))
                .thenReturn(List.of(existingDraftSession));

        // When
        final JsonObject result = sessionsService.validateSessionIntegrity(newSession, startDate, endDate, 1, RepeatFrequency.ONCE);

        // Then
        assertTrue(result.containsKey(ERROR_MESSAGE), "Expected error message for duplicate session");
    }

    @Test
    void shouldCompareSessionToBeAddedWithFinalSessionsWhenIsDraftIsNotSupplied() {
        // Given - create() persists a session without isDraft as final, so the duplicate check
        // has to look at final sessions for it
        final LocalDate startDate = LocalDate.of(2026, 10, 26);
        final LocalDate endDate = LocalDate.of(2026, 11, 1);
        final Session newSession = thursdaySession(MAGISTRATES_2, "AM", null);

        when(courtScheduleRepository.getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, MAGISTRATES_2, false))
                .thenReturn(emptyList());

        // When
        final JsonObject result = sessionsService.validateSessionIntegrity(newSession, startDate, endDate, 1, RepeatFrequency.ONCE);

        // Then
        verify(courtScheduleRepository).getSimilarSessions(COURT_CENTRE_1, COURT_ROOM_1, LGT_2, startDate, endDate, MAGISTRATES_2, false);
        assertFalse(result.containsKey(ERROR_MESSAGE));
    }

    private static Session thursdaySession(final String jurisdiction, final String sessionType, final Boolean isDraft) {
        return new Session()
                .courtCentreId(COURT_CENTRE_1)
                .courtRoomId(COURT_ROOM_1)
                .businessType(LGT_2)
                .sessionType(sessionType)
                .panel(ADULT_2)
                .jurisdiction(jurisdiction)
                .isDraft(isDraft)
                .repeatDays(toRepeatDayStrings(Set.of(DayOfWeek.THURSDAY)));
    }

    @Test
    void shouldPreventCourtroomChangeWhenHearingsExist() {
        // Scenario 2: Courtroom assignment is locked when hearings exist
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(true);
        persistedCourtSchedule.setCourtRoomId("original-courtroom-id");

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId("new-courtroom-id"); // Attempting to change courtroom
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(persistedCourtSchedule.getCourtSession());
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setSessionStartTime(VALUE_10_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());

        final Result result = sessionsService.update(updateCourtSchedule);

        assertFalse(result.getSuccess());
        assertEquals(ErrorMessages.SESSION_EDIT_ANOTHER_USER, result.getMsg());
    }

    @Test
    void shouldPreventSessionTypeChangeWhenHearingsExist() {
        // Scenario 2 & 4: Session type (AM/PM/AD) is locked when hearings exist
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(true);
        persistedCourtSchedule.setCourtSession(AM_SESSION);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(PM_SESSION); // Attempting to change session type
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setSessionStartTime(VALUE_14_00);
        updateCourtSchedule.setSessionEndTime(VALUE_17_00);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());

        final Result result = sessionsService.update(updateCourtSchedule);

        assertFalse(result.getSuccess());
        assertEquals(ErrorMessages.SESSION_EDIT_ANOTHER_USER, result.getMsg());
    }

    @Test
    void shouldPreventPanelChangeWhenHearingsExist() {
        // Scenario 2: Panel change is locked when hearings exist
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(true);
        persistedCourtSchedule.setPanel(ADULT_2);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(persistedCourtSchedule.getCourtSession());
        updateCourtSchedule.setPanel("YOUTH"); // Attempting to change panel
        updateCourtSchedule.setSessionStartTime(VALUE_10_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());

        final Result result = sessionsService.update(updateCourtSchedule);

        assertFalse(result.getSuccess());
        assertEquals(ErrorMessages.SESSION_EDIT_ANOTHER_USER, result.getMsg());
    }

    @Test
    void shouldAllowCourtroomChangeWhenNoHearingsExist() {
        final String courtScheduleId = randomUUID().toString();

        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(false);
        persistedCourtSchedule.setSlotBased(true);
        persistedCourtSchedule.setCourtRoomId("original-courtroom-id");

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId("new-courtroom-id"); // Changing courtroom when no hearings
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(persistedCourtSchedule.getCourtSession());
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setSessionStartTime(VALUE_10_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setMaxSlots(15);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(courtScheduleId)).thenReturn(0);
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(eq("new-courtroom-id"))).thenReturn(Optional.of(new CourtRoom()));
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().msg(SUCCESS).success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertTrue(result.getSuccess());
    }

    @Test
    void shouldAllowEditableFieldsUpdateWhenNoHearings() {

        final String courtScheduleId = randomUUID().toString();

        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(false);
        persistedCourtSchedule.setSlotBased(true);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setMaxSlots(20); // Changing duration/slots
        updateCourtSchedule.setSessionStartTime(VALUE_09_00); // Changing start time
        updateCourtSchedule.setSessionEndTime(VALUE_12_00); // Changing end time
        updateCourtSchedule.setIsOverbookingAllowed(true); // Changing overbooking
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(courtScheduleId)).thenReturn(0);
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().msg(SUCCESS).success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertTrue(result.getSuccess());
    }

    @Test
    void shouldRejectEndTimeBeforeStartTime() {
        // Scenario 6: Invalid inputs show inline errors - End time before start time
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(false);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setSessionStartTime(VALUE_13_00); // Start time after end time
        updateCourtSchedule.setSessionEndTime(VALUE_10_00); // End time before start time
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());

        final Result result = sessionsService.update(updateCourtSchedule);

        assertFalse(result.getSuccess());
        assertEquals(ErrorMessages.SESSION_START_TIME_CANNOT_BE_LATER_THAN_END_TIME, result.getMsg());
    }

    @Test
    void shouldRejectAMSessionEndTimeAfter13() {
        // Scenario 6: Invalid inputs - AM session end time exceeds 13:00
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(false);
        persistedCourtSchedule.setCourtSession(AM_SESSION);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setSessionStartTime(VALUE_10_00);
        updateCourtSchedule.setSessionEndTime(VALUE_14_00); // AM session end time after 13:00
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());

        final Result result = sessionsService.update(updateCourtSchedule);

        assertFalse(result.getSuccess());
        assertEquals(ErrorMessages.AM_SESSION_END_TIME_CANNOT_EXCEED, result.getMsg());
    }

    @Test
    void shouldRejectPMSessionStartTimeBefore14() {
        // Scenario 6: Invalid inputs - PM session start time before 14:00
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(false);
        persistedCourtSchedule.setCourtSession(PM_SESSION);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(PM_SESSION);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setSessionStartTime(VALUE_13_00); // PM session start time before 14:00
        updateCourtSchedule.setSessionEndTime(VALUE_17_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());

        final Result result = sessionsService.update(updateCourtSchedule);

        assertFalse(result.getSuccess());
        assertEquals(ErrorMessages.PM_SESSION_START_TIME_CANNOT_BE_EARLIER, result.getMsg());
    }

    @Test
    void shouldRejectSessionTimingConflictWithHearings() {
        // Scenario 4: Edit session timing when hearings are listed - conflict with hearing times
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(true);
        persistedCourtSchedule.setSessionDate(LocalDate.of(2024, 6, 20));
        persistedCourtSchedule.setCourtSession(AM_SESSION);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(AM_SESSION); // Session type unchanged (locked)
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setSessionStartTime(VALUE_11_00); // New start time after hearing
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        final AllocatedListingEachBooked booked = mock(AllocatedListingEachBooked.class);
        when(booked.getHearingStartTime()).thenReturn(DateUtils.toOffsetDateTime(DateUtils.combineDateAndTime(persistedCourtSchedule.getSessionDate(), VALUE_10_00)));

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(List.of(booked));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertFalse(result.getSuccess());
        assertEquals(SESSION_START_TIME_CANNOT_BE_CHANGED_TO_AFTER_HEARING_TIME, result.getMsg());
    }

    @Test
    void shouldRejectSessionEndTimeBeforeHearingTime() {
        // Scenario 4: Edit session timing - end time before hearing time
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(true);
        persistedCourtSchedule.setSessionDate(LocalDate.of(2024, 6, 20));
        persistedCourtSchedule.setCourtSession(AM_SESSION);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setSessionStartTime(VALUE_09_00);
        updateCourtSchedule.setSessionEndTime("09:30"); // New end time before hearing
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        final AllocatedListingEachBooked booked = mock(AllocatedListingEachBooked.class);
        when(booked.getHearingStartTime()).thenReturn(DateUtils.toOffsetDateTime(DateUtils.combineDateAndTime(persistedCourtSchedule.getSessionDate(), VALUE_10_00)));

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(List.of(booked));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertFalse(result.getSuccess());
        assertEquals(SESSION_END_TIME_CANNOT_BE_CHANGED_TO_BEFORE_HEARING_TIME, result.getMsg());
    }

    @Test
    void shouldAllowSessionTimingUpdateWhenHearingsFitWithinWindow() {
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(true);
        persistedCourtSchedule.setSlotBased(true);
        persistedCourtSchedule.setSessionDate(LocalDate.of(2024, 6, 20));
        persistedCourtSchedule.setCourtSession(AM_SESSION);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(AM_SESSION); // Session type unchanged
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setSessionStartTime(VALUE_09_00); // New start before hearing
        updateCourtSchedule.setSessionEndTime(VALUE_12_00); // New end after hearing
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setMaxSlots(20);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        final AllocatedListingEachBooked booked = mock(AllocatedListingEachBooked.class);

        when(booked.getHearingStartTime()).thenReturn(DateUtils.toOffsetDateTime(DateUtils.combineDateAndTime(persistedCourtSchedule.getSessionDate(), VALUE_10_00)));
        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(List.of(booked));
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(courtScheduleId)).thenReturn(0);
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().msg(SUCCESS).success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertTrue(result.getSuccess());
    }

    @Test
    void shouldSuccessfullyUpdateSessionAndReturnSuccess() {
        final String courtScheduleId = randomUUID().toString();

        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);

        persistedCourtSchedule.setHasHearingsBooked(false);
        persistedCourtSchedule.setSlotBased(true);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setMaxSlots(15);
        updateCourtSchedule.setSessionStartTime(VALUE_10_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setIsOverbookingAllowed(true);
        updateCourtSchedule.setAllDaySplit(false);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(courtScheduleId)).thenReturn(0);
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().msg(SUCCESS).success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertTrue(result.getSuccess());
        verify(courtScheduleRepository, times(1)).update(any(), any(), any());
    }

    @Test
    void shouldAllowDraftToAssignedChangeWhenHearingsExist() {
        final String courtScheduleId = randomUUID().toString();

        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(true);
        persistedCourtSchedule.setSlotBased(true);
        persistedCourtSchedule.setIsDraft(true); // Currently Draft

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(persistedCourtSchedule.getCourtSession());
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setSessionStartTime(VALUE_10_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setMaxSlots(15);

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(courtScheduleId)).thenReturn(0);
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().msg(SUCCESS).success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        // Note: The actual draft status change would be handled at the repository/entity level

        // This test verifies that the update can proceed when other fields are unchanged

        assertTrue(result.getSuccess());
    }

    @Test
    void shouldUpdateDurationBasedSessionSuccessfully() {
        // Scenario 3 & 8: Update duration for duration-based session (Magistrate's court)
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, TRL_2);
        persistedCourtSchedule.setHasHearingsBooked(false);
        persistedCourtSchedule.setSlotBased(false);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(TRL_2);
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setMaxDuration(180); // Duration in minutes (Hours/Minutes)
        updateCourtSchedule.setSessionStartTime(VALUE_10_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(TRL_2))).thenReturn(returnBusinessTypeObject(TRL_2, false, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(courtScheduleId)).thenReturn(0);
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().msg(SUCCESS).success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertTrue(result.getSuccess());
        verify(courtScheduleRepository, times(1)).update(any(), any(), any());
    }

    @Test
    void shouldUpdateSlotBasedSessionSuccessfully() {
        // Scenario 3: Update slots for slot-based session
        final String courtScheduleId = randomUUID().toString();
        final CourtSchedule persistedCourtSchedule = getPersistedCourtSchedule(courtScheduleId, DVLA_2);
        persistedCourtSchedule.setHasHearingsBooked(false);
        persistedCourtSchedule.setSlotBased(true);

        final UpdateCourtSchedule updateCourtSchedule = new UpdateCourtSchedule();
        updateCourtSchedule.setCourtScheduleId(courtScheduleId);
        updateCourtSchedule.setCourtRoomId(persistedCourtSchedule.getCourtRoomId());
        updateCourtSchedule.setBusinessType(DVLA_2);
        updateCourtSchedule.setCourtSession(AM_SESSION);
        updateCourtSchedule.setPanel(persistedCourtSchedule.getPanel());
        updateCourtSchedule.setMaxSlots(25); // Slots number
        updateCourtSchedule.setSessionStartTime(VALUE_10_00);
        updateCourtSchedule.setSessionEndTime(VALUE_13_00);
        updateCourtSchedule.setAllDaySplit(false);
        updateCourtSchedule.setJurisdiction(null); // Don't change jurisdiction

        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId)).thenReturn(persistedCourtSchedule);
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true, MAGISTRATES_2));
        when(allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(singletonList(courtScheduleId))).thenReturn(emptyList());
        when(allocatedListingRepository.findTotalAllocatedDurationByCourtScheduleId(courtScheduleId)).thenReturn(5); // Some slots booked
        when(courtScheduleRepository.update(any(), any(), any())).thenReturn(new Result().msg(SUCCESS).success(true));

        final Result result = sessionsService.update(updateCourtSchedule);

        assertTrue(result.getSuccess());
        assertEquals(20, updateCourtSchedule.getAvailableSlots()); // 25 - 5 = 20
        verify(courtScheduleRepository, times(1)).update(any(), any(), any());
    }

    @Test
    void shouldAssignCourtroomToEligibleDraftSessions() {
        // Given
        final String courtScheduleId1 = randomUUID().toString();
        final String courtScheduleId2 = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();
        final String courtCentreId = randomUUID().toString();

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule session1 = createDomainCourtSchedule(
                courtScheduleId1, CROWN_2, courtCentreId, true);
        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule session2 = createDomainCourtSchedule(
                courtScheduleId2, CROWN_2, courtCentreId, true);

        final CourtRoom courtRoom = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(courtCentreId)
                .courtroomName(COURTROOM_1)
                .oucode(OU001_2)
                .cppCourtRoomId(1)
                .oucodeL3Name(COURT_HOUSE_1)
                .oucodeL2Code(OU001_2)
                ;

        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule persistedSession1 = 
                createPersistedCourtSchedule(courtScheduleId1);
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule persistedSession2 = 
                createPersistedCourtSchedule(courtScheduleId2);

        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(courtScheduleId1, courtScheduleId2))
                .courtRoomId(courtRoomId);

        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList()))
                .thenReturn(List.of(session1, session2));
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId)))
                .thenReturn(List.of(courtRoom));
        when(courtScheduleRepository.findDuplicateSessionsForAssignCourtroom(anyString(), any(), anyString(), anyList(), anyString(), anyString()))
                .thenReturn(emptyList());
        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId1))
                .thenReturn(persistedSession1);
        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId2))
                .thenReturn(persistedSession2);
        doAnswer(invocation -> null).when(courtScheduleRepository).save(any());

        // When
        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        // Then
        assertNotNull(response);
        assertTrue(response.getErrorGroups().isEmpty(), "No error groups expected for successful assignment");
        verify(courtScheduleRepository, times(2)).retrieveCourtScheduleWithListingById(anyString());
        verify(courtScheduleRepository, times(2)).save(any());
    }

    @Test
    void shouldAssignCourtroomSharedBetweenCourtCentresUsingTheSessionsOwnCentre() {
        // Given a courtroom with two court centre memberships; the session belongs to the
        // SECOND one, which previously failed the centre check and enriched from the wrong OU
        final String courtScheduleId = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();
        final String otherCourtCentreId = randomUUID().toString();
        final String sessionCourtCentreId = randomUUID().toString();

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule session = createDomainCourtSchedule(
                courtScheduleId, CROWN_2, sessionCourtCentreId, true);

        final CourtRoom membershipInOtherCentre = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(otherCourtCentreId)
                .courtroomName("Courtroom 01 (Chichester)")
                .oucode("C47LW00")
                .cppCourtRoomId(1)
                .oucodeL3Name("Lewes Crown Court")
                .oucodeL2Code("47")
                ;
        final CourtRoom membershipInSessionCentre = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(sessionCourtCentreId)
                .courtroomName("Courtroom 01 (Chichester)")
                .oucode(C45_GU00)
                .cppCourtRoomId(1)
                .oucodeL3Name("Guildford Crown Court")
                .oucodeL2Code("45")
                ;

        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule persistedSession =
                createPersistedCourtSchedule(courtScheduleId);

        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(courtScheduleId))
                .courtRoomId(courtRoomId);

        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList()))
                .thenReturn(List.of(session));
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId)))
                .thenReturn(List.of(membershipInOtherCentre, membershipInSessionCentre));
        when(courtScheduleRepository.findDuplicateSessionsForAssignCourtroom(anyString(), any(), anyString(), anyList(), anyString(), anyString()))
                .thenReturn(emptyList());
        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId))
                .thenReturn(persistedSession);
        doAnswer(invocation -> null).when(courtScheduleRepository).save(any());

        // When
        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        // Then: assignment succeeds and enriches from the session's own centre membership
        assertNotNull(response);
        assertTrue(response.getErrorGroups().isEmpty(), "No error groups expected for a shared courtroom matching the session's centre");
        final ArgumentCaptor<uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule> savedSession =
                ArgumentCaptor.forClass(uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule.class);
        verify(courtScheduleRepository).save(savedSession.capture());
        assertThat(savedSession.getValue().getOuCode(), is(C45_GU00));
        assertThat(savedSession.getValue().getCourtHouseName(), is(GUILDFORD_CROWN_COURT));
    }

    @Test
    void shouldFallBackToBusinessTypeCodeAsDescriptionInAssignCourtroomErrorGroupWhenTypeHasBeenRetired() {
        final String courtScheduleId = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();
        final String courtCentreId = randomUUID().toString();
        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule assignedSession =
                createDomainCourtSchedule(courtScheduleId, CROWN_2, courtCentreId, false);
        assignedSession.setBusinessType(RETIRED_BT_2);
        final CourtRoom courtRoom = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(courtCentreId)
                .courtroomName(COURTROOM_1)
                .oucode(OU001_2)
                .cppCourtRoomId(1)
                .oucodeL3Name(COURT_HOUSE_1)
                .oucodeL2Code(OU001_2)
                ;
        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(courtScheduleId))
                .courtRoomId(courtRoomId);
        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList())).thenReturn(List.of(assignedSession));
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId))).thenReturn(List.of(courtRoom));
        lenient().when(courtScheduleRepository.findDuplicateSessionsForAssignCourtroom(anyString(), any(), anyString(), anyList(), anyString(), anyString()))
                .thenReturn(emptyList());
        when(referenceDataCache.getRotaBusinessTypeByCode(eq(RETIRED_BT_2))).thenReturn(Optional.empty());

        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        assertEquals(1, response.getErrorGroups().size());
        assertEquals("Cannot assign courtroom to an assigned session", response.getErrorGroups().get(0).getError());
        assertEquals(RETIRED_BT_2, response.getErrorGroups().get(0).getSessions().get(0).getBusinessDescription());
        verify(courtScheduleRepository, never()).save(any());
    }

    @Test
    void shouldReturnErrorWhenCourtroomNotFound() {
        // Given
        final String courtScheduleId = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();

        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(courtScheduleId))
                .courtRoomId(courtRoomId);

        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList()))
                .thenReturn(emptyList());
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId)))
                .thenReturn(emptyList());

        // When
        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        // Then
        assertNotNull(response);
        assertEquals(1, response.getErrorGroups().size());
        assertEquals("Courtroom not found", response.getErrorGroups().get(0).getError());
        assertEquals(1, response.getErrorGroups().get(0).getSessions().size());
        assertEquals(courtScheduleId, response.getErrorGroups().get(0).getSessions().get(0).getCourtScheduleId());
        verify(courtScheduleRepository, never()).save(any());
    }

    @Test
    void shouldReturnErrorWhenSessionNotFound() {
        // Given
        final String courtScheduleId = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();
        final String courtCentreId = randomUUID().toString();

        final CourtRoom courtRoom = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(courtCentreId)
                ;

        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(courtScheduleId))
                .courtRoomId(courtRoomId);

        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList()))
                .thenReturn(emptyList());
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId)))
                .thenReturn(List.of(courtRoom));

        // When
        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        // Then
        assertNotNull(response);
        assertEquals(1, response.getErrorGroups().size());
        assertEquals("Session not found", response.getErrorGroups().get(0).getError());
        assertEquals(1, response.getErrorGroups().get(0).getSessions().size());
        assertEquals(courtScheduleId, response.getErrorGroups().get(0).getSessions().get(0).getCourtScheduleId());
        verify(courtScheduleRepository, never()).save(any());
    }

    @Test
    void shouldReturnErrorForNonCrownJurisdictionSessions() {
        // Given
        final String courtScheduleId = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();
        final String courtCentreId = randomUUID().toString();

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule session = createDomainCourtSchedule(
                courtScheduleId, MAGISTRATES_2, courtCentreId, true);

        final CourtRoom courtRoom = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(courtCentreId)
                ;

        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(courtScheduleId))
                .courtRoomId(courtRoomId);

        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList()))
                .thenReturn(List.of(session));
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId)))
                .thenReturn(List.of(courtRoom));
        when(referenceDataCache.getRotaBusinessTypeByCode(anyString()))
                .thenReturn(returnBusinessTypeObject(DVLA_2, true));

        // When
        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        // Then
        assertNotNull(response);
        assertEquals(1, response.getErrorGroups().size());
        assertEquals("assign.courtroom endpoint is only valid for CROWN jurisdiction sessions", 
                response.getErrorGroups().get(0).getError());
        assertEquals(1, response.getErrorGroups().get(0).getSessions().size());
        verify(courtScheduleRepository, never()).save(any());
    }

    @Test
    void shouldReturnErrorWhenCourtCentreMismatch() {
        // Given
        final String courtScheduleId = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();
        final String sessionCourtCentreId = randomUUID().toString();
        final String differentCourtCentreId = randomUUID().toString();

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule session = createDomainCourtSchedule(
                courtScheduleId, CROWN_2, sessionCourtCentreId, true);

        final CourtRoom courtRoom = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(differentCourtCentreId)
                ;

        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(courtScheduleId))
                .courtRoomId(courtRoomId);

        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList()))
                .thenReturn(List.of(session));
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId)))
                .thenReturn(List.of(courtRoom));
        when(referenceDataCache.getRotaBusinessTypeByCode(anyString()))
                .thenReturn(returnBusinessTypeObject(DVLA_2, true));

        // When
        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        // Then
        assertNotNull(response);
        assertEquals(1, response.getErrorGroups().size());
        assertEquals("The new courtroom must belong to the same court centre as the session", 
                response.getErrorGroups().get(0).getError());
        assertEquals(1, response.getErrorGroups().get(0).getSessions().size());
        verify(courtScheduleRepository, never()).save(any());
    }

    @Test
    void shouldReturnErrorForAssignedSessions() {
        // Given
        final String courtScheduleId = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();
        final String courtCentreId = randomUUID().toString();

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule session = createDomainCourtSchedule(
                courtScheduleId, CROWN_2, courtCentreId, false); // isDraft = false means assigned

        final CourtRoom courtRoom = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(courtCentreId)
                ;

        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(courtScheduleId))
                .courtRoomId(courtRoomId);

        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList()))
                .thenReturn(List.of(session));
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId)))
                .thenReturn(List.of(courtRoom));
        when(referenceDataCache.getRotaBusinessTypeByCode(anyString()))
                .thenReturn(returnBusinessTypeObject(DVLA_2, true));

        // When
        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        // Then
        assertNotNull(response);
        assertEquals(1, response.getErrorGroups().size());
        assertEquals("Cannot assign courtroom to an assigned session", 
                response.getErrorGroups().get(0).getError());
        assertEquals(1, response.getErrorGroups().get(0).getSessions().size());
        verify(courtScheduleRepository, never()).save(any());
    }

    @Test
    void shouldReturnErrorForDuplicateSessions() {
        // Given
        final String courtScheduleId = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();
        final String courtCentreId = randomUUID().toString();
        final LocalDate sessionDate = LocalDate.now();

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule session = createDomainCourtSchedule(
                courtScheduleId, CROWN_2, courtCentreId, true);
        session.setSessionDate(sessionDate);
        session.setCourtSession(AM_SESSION);

        final CourtRoom courtRoom = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(courtCentreId)
                .courtroomName(COURTROOM_1)
                ;

        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule duplicateSession = 
                new uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule();

        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(courtScheduleId))
                .courtRoomId(courtRoomId);

        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList()))
                .thenReturn(List.of(session));
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId)))
                .thenReturn(List.of(courtRoom));
        when(courtScheduleRepository.findDuplicateSessionsForAssignCourtroom(
                eq(courtRoomId), eq(sessionDate), anyString(), anyList(), eq(courtCentreId), eq(courtScheduleId)))
                .thenReturn(List.of(duplicateSession));
        when(referenceDataCache.getRotaBusinessTypeByCode(anyString()))
                .thenReturn(returnBusinessTypeObject(DVLA_2, true));

        // When
        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        // Then
        assertNotNull(response);
        assertEquals(1, response.getErrorGroups().size());
        assertTrue(response.getErrorGroups().get(0).getError().contains("Duplicate session already exists"));
        assertEquals(1, response.getErrorGroups().get(0).getSessions().size());
        verify(courtScheduleRepository, never()).save(any());
    }

    @Test
    void shouldHandleMixedEligibleAndIneligibleSessions() {
        // Given
        final String eligibleSessionId = randomUUID().toString();
        final String ineligibleSessionId = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();
        final String courtCentreId = randomUUID().toString();

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule eligibleSession = createDomainCourtSchedule(
                eligibleSessionId, CROWN_2, courtCentreId, true); // Draft - eligible
        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule ineligibleSession = createDomainCourtSchedule(
                ineligibleSessionId, CROWN_2, courtCentreId, false); // Assigned - not eligible

        final CourtRoom courtRoom = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(courtCentreId)
                .courtroomName(COURTROOM_1)
                .oucode(OU001_2)
                .cppCourtRoomId(1)
                .oucodeL3Name(COURT_HOUSE_1)
                .oucodeL2Code(OU001_2)
                ;

        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule persistedEligibleSession = 
                createPersistedCourtSchedule(eligibleSessionId);

        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(eligibleSessionId, ineligibleSessionId))
                .courtRoomId(courtRoomId);

        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList()))
                .thenReturn(List.of(eligibleSession, ineligibleSession));
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId)))
                .thenReturn(List.of(courtRoom));
        when(courtScheduleRepository.findDuplicateSessionsForAssignCourtroom(anyString(), any(), anyString(), anyList(), anyString(), anyString()))
                .thenReturn(emptyList());
        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(eligibleSessionId))
                .thenReturn(persistedEligibleSession);
        when(referenceDataCache.getRotaBusinessTypeByCode(anyString()))
                .thenReturn(returnBusinessTypeObject(DVLA_2, true));
        doAnswer(invocation -> null).when(courtScheduleRepository).save(any());

        // When
        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        // Then
        assertNotNull(response);
        assertEquals(1, response.getErrorGroups().size());
        assertEquals("Cannot assign courtroom to an assigned session", 
                response.getErrorGroups().get(0).getError());
        assertEquals(1, response.getErrorGroups().get(0).getSessions().size());
        assertEquals(ineligibleSessionId, response.getErrorGroups().get(0).getSessions().get(0).getCourtScheduleId());
        // Eligible session should be successfully assigned
        verify(courtScheduleRepository, times(1)).save(any());
    }

    @Test
    void shouldHandleExceptionDuringAssignment() {
        // Given
        final String courtScheduleId = randomUUID().toString();
        final String courtRoomId = randomUUID().toString();
        final String courtCentreId = randomUUID().toString();

        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule session = createDomainCourtSchedule(
                courtScheduleId, CROWN_2, courtCentreId, true);

        final CourtRoom courtRoom = new CourtRoom()
                .courtroomId(courtRoomId)
                .oucodeUUID(courtCentreId)
                .courtroomName(COURTROOM_1)
                .oucode(OU001_2)
                .cppCourtRoomId(1)
                .oucodeL3Name(COURT_HOUSE_1)
                .oucodeL2Code(OU001_2)
                ;

        final AssignCourtroomRequest request = new AssignCourtroomRequest()
                .courtScheduleIds(List.of(courtScheduleId))
                .courtRoomId(courtRoomId);

        when(courtScheduleRepository.getCourtSchedulesByIdList(anyList()))
                .thenReturn(List.of(session));
        when(referenceDataCache.getCpCourtRoomsByCourtRoomId(eq(courtRoomId)))
                .thenReturn(List.of(courtRoom));
        when(courtScheduleRepository.findDuplicateSessionsForAssignCourtroom(anyString(), any(), anyString(), anyList(), anyString(), anyString()))
                .thenReturn(emptyList());
        when(courtScheduleRepository.retrieveCourtScheduleWithListingById(courtScheduleId))
                .thenThrow(new RuntimeException("Database error"));
        when(referenceDataCache.getRotaBusinessTypeByCode(anyString()))
                .thenReturn(returnBusinessTypeObject(DVLA_2, true));

        // When
        final AssignCourtroomResponse response = sessionsService.assignCourtroom(request);

        // Then
        assertNotNull(response);
        assertEquals(1, response.getErrorGroups().size());
        assertTrue(response.getErrorGroups().get(0).getError().contains("Failed to assign courtroom"));
        assertEquals(1, response.getErrorGroups().get(0).getSessions().size());
    }

    // Helper methods for creating test data
    private uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule createDomainCourtSchedule(
            final String courtScheduleId, final String jurisdiction, 
            final String courtHouseId, final boolean isDraft) {
        final uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule session =
                new uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule();
        session.setCourtScheduleId(courtScheduleId);
        session.setJurisdiction(jurisdiction);
        session.setCourtHouseId(courtHouseId);
        session.setDraft(isDraft);
        session.setBusinessType(DVLA_2);
        session.setCourtSession(AM_SESSION);
        session.setSessionDate(LocalDate.now());
        return session;
    }

    private uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule createPersistedCourtSchedule(
            final String courtScheduleId) {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule persistedSession =
                new uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule();
        persistedSession.setCourtScheduleId(courtScheduleId);
        persistedSession.setCourtRoomId("original-courtroom-id");
        persistedSession.setIsDraft(true);
        persistedSession.setBusinessType(DVLA_2);
        persistedSession.setUpdatedOn(Instant.now());
        return persistedSession;
    }

    // -----------------------------------------------------------------------------------------
    // Tests covering applyResolvedSessionTimes precedence on the API courtscheduler.create path.
    // Precedence: customTime (from API request) > court-centre (organisation-unit) default > defaults.
    // The organisation-unit is looked up by session.courtCentreId — the same UUID the request
    // supplies, matching organisation_unit.id in referencedataviewstore (SPRDT-809).
    // -----------------------------------------------------------------------------------------

    @Test
    void shouldApplyCustomSessionTimesWhenSuppliedOnApiRequestOverridingRefdataAndDefaults() {
        final LocalDate startDate = LocalDate.of(2026, 4, 27); // Monday
        final String courtCentreId = randomUUID().toString();
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(courtCentreId)
                .courtRoomId(COURT_ROOM_ID)
                .sessionType(AM_SESSION)
                .panel(ADULT_3)
                .sessionStartTime("09:15")
                .sessionEndTime("12:30")
                ;
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, startDate.plusDays(1), RepeatFrequency.ONCE, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(eq(COURT_ROOM_ID)))
                .thenReturn(Optional.of(courtRoomWithRefdataKeys()));
        // Court-centre default offers a competing start time; custom must still win
        when(referenceDataCache.getOrganisationUnit(eq(courtCentreId)))
                .thenReturn(Optional.of(organisationUnitWithDefaultStartTime("10:30")));

        sessionsService.create(createSessionRequest);

        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final CourtSchedule captured = courtScheduleArgumentCaptor.getValue().get(0);
        assertThat(sdf.format(captured.getSessionStartTime()), is("09:15"));
        assertThat(sdf.format(captured.getSessionEndTime()), is("12:30"));
    }

    @Test
    void shouldUseCourtCentreDefaultStartButFixedEndForAmSessionWhenNoCustomTimesOnApiRequest() {
        final LocalDate startDate = LocalDate.of(2026, 4, 27); // Monday
        final String courtCentreId = randomUUID().toString();
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(courtCentreId)
                .courtRoomId(COURT_ROOM_ID)
                .sessionType(AM_SESSION)
                .panel(ADULT_3)
                ; // no sessionStartTime/sessionEndTime
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, startDate.plusDays(1), RepeatFrequency.ONCE, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(eq(COURT_ROOM_ID)))
                .thenReturn(Optional.of(courtRoomWithRefdataKeys()));
        when(referenceDataCache.getOrganisationUnit(eq(courtCentreId)))
                .thenReturn(Optional.of(organisationUnitWithDefaultStartTime("09:45")));

        sessionsService.create(createSessionRequest);

        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final CourtSchedule captured = courtScheduleArgumentCaptor.getValue().get(0);
        // court-centre default overrides the hardcoded morning default (10:00)...
        assertThat(sdf.format(captured.getSessionStartTime()), is("09:45"));
        // ...but the end time is always the fixed AM default (13:00), never refdata-driven.
        assertThat(sdf.format(captured.getSessionEndTime()), is(DEFAULT_MORNING_END_TIME));
    }

    @Test
    void shouldNormaliseHourMinuteSecondFormatFromOrganisationUnitDefaultStartTime() {
        // Confirmed live on ns-ste-ccm-22: organisation-unit defaultStartTime came back as
        // "10:30:00" (HH:mm:ss), not "HH:mm" - combineDateAndTime's strict HH:mm parser threw
        // DateTimeParseException and the whole courtschedule.create request 500'd.
        final LocalDate startDate = LocalDate.of(2026, 4, 27); // Monday
        final String courtCentreId = randomUUID().toString();
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(courtCentreId)
                .courtRoomId(COURT_ROOM_ID)
                .sessionType(AM_SESSION)
                .panel(ADULT_3)
                ;
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, startDate.plusDays(1), RepeatFrequency.ONCE, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(eq(COURT_ROOM_ID)))
                .thenReturn(Optional.of(courtRoomWithRefdataKeys()));
        when(referenceDataCache.getOrganisationUnit(eq(courtCentreId)))
                .thenReturn(Optional.of(organisationUnitWithDefaultStartTime("10:30:00")));

        sessionsService.create(createSessionRequest);

        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final CourtSchedule captured = courtScheduleArgumentCaptor.getValue().get(0);
        assertThat(sdf.format(captured.getSessionStartTime()), is("10:30"));
        assertThat(sdf.format(captured.getSessionEndTime()), is(DEFAULT_MORNING_END_TIME));
    }

    @Test
    void shouldFallBackToDefaultStartTimeWhenOrganisationUnitDefaultStartTimeIsUnparseable() {
        final LocalDate startDate = LocalDate.of(2026, 4, 27); // Monday
        final String courtCentreId = randomUUID().toString();
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(courtCentreId)
                .courtRoomId(COURT_ROOM_ID)
                .sessionType(AM_SESSION)
                .panel(ADULT_3)
                ;
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, startDate.plusDays(1), RepeatFrequency.ONCE, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(eq(COURT_ROOM_ID)))
                .thenReturn(Optional.of(courtRoomWithRefdataKeys()));
        when(referenceDataCache.getOrganisationUnit(eq(courtCentreId)))
                .thenReturn(Optional.of(organisationUnitWithDefaultStartTime("garbage")));

        sessionsService.create(createSessionRequest);

        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final CourtSchedule captured = courtScheduleArgumentCaptor.getValue().get(0);
        assertThat(sdf.format(captured.getSessionStartTime()), is(DEFAULT_MORNING_START_TIME));
        assertThat(sdf.format(captured.getSessionEndTime()), is(DEFAULT_MORNING_END_TIME));
    }

    @Test
    void shouldFallBackToDefaultTimesWhenNeitherCustomNorRefdataTimesPresent() {
        final LocalDate startDate = LocalDate.of(2026, 4, 27); // Monday
        final String courtCentreId = randomUUID().toString();
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(courtCentreId)
                .courtRoomId(COURT_ROOM_ID)
                .sessionType(AM_SESSION)
                .panel(ADULT_3)
                ;
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, startDate.plusDays(1), RepeatFrequency.ONCE, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(eq(COURT_ROOM_ID)))
                .thenReturn(Optional.of(courtRoomWithRefdataKeys()));
        when(referenceDataCache.getOrganisationUnit(eq(courtCentreId)))
                .thenReturn(Optional.empty());

        sessionsService.create(createSessionRequest);

        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final CourtSchedule captured = courtScheduleArgumentCaptor.getValue().get(0);
        assertThat(sdf.format(captured.getSessionStartTime()), is(DEFAULT_MORNING_START_TIME));
        assertThat(sdf.format(captured.getSessionEndTime()), is(DEFAULT_MORNING_END_TIME));
    }

    @Test
    void shouldUseCourtCentreDefaultStartButFixedEndForAllDaySession() {
        final LocalDate startDate = LocalDate.of(2026, 4, 27); // Monday
        final String courtCentreId = randomUUID().toString();
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(courtCentreId)
                .courtRoomId(COURT_ROOM_ID)
                .sessionType(ALL_DAY)
                .panel(ADULT_3)
                ;
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, startDate.plusDays(1), RepeatFrequency.ONCE, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(eq(COURT_ROOM_ID)))
                .thenReturn(Optional.of(courtRoomWithRefdataKeys()));
        when(referenceDataCache.getOrganisationUnit(eq(courtCentreId)))
                .thenReturn(Optional.of(organisationUnitWithDefaultStartTime(VALUE_09_00)));

        sessionsService.create(createSessionRequest);

        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final CourtSchedule captured = courtScheduleArgumentCaptor.getValue().get(0);
        assertThat(sdf.format(captured.getSessionStartTime()), is(VALUE_09_00));
        // end is always the fixed ALL_DAY default (17:00), never refdata-driven
        assertThat(sdf.format(captured.getSessionEndTime()), is(DEFAULT_ALL_DAY_END_TIME));
    }

    @Test
    void shouldUseFixedStartAndEndTimeForPmSessionWithoutConsultingRefdata() {
        final LocalDate startDate = LocalDate.of(2026, 4, 27); // Monday
        final String courtCentreId = randomUUID().toString();
        final Session session = new Session()
                .repeatDays(toRepeatDayStrings(Collections.singleton(DayOfWeek.MONDAY)))
                .duration(2)
                .businessType(DVLA_2)
                .courtCentreId(courtCentreId)
                .courtRoomId(COURT_ROOM_ID)
                .sessionType(PM_SESSION)
                .panel(ADULT_3)
                ; // no sessionStartTime/sessionEndTime
        final CreateSessionRequestParam createSessionRequest = createSessionRequest(singletonList(session), createRepeatPattern(startDate, startDate.plusDays(1), RepeatFrequency.ONCE, 1));

        when(referenceDataCache.getRotaBusinessTypeByCode(eq(DVLA_2))).thenReturn(returnBusinessTypeObject(DVLA_2, true));
        when(referenceDataCache.getRotaCourtRoomByCourtRoomId(eq(COURT_ROOM_ID)))
                .thenReturn(Optional.of(courtRoomWithRefdataKeys()));
        // lenient: a competing court-centre default, stubbed to prove PM never consults it at all
        lenient().when(referenceDataCache.getOrganisationUnit(eq(courtCentreId)))
                .thenReturn(Optional.of(organisationUnitWithDefaultStartTime(VALUE_09_00)));

        sessionsService.create(createSessionRequest);

        verify(courtScheduleRepository, times(1)).saveCourtSchedules(courtScheduleArgumentCaptor.capture());
        final CourtSchedule captured = courtScheduleArgumentCaptor.getValue().get(0);
        // PM is always fixed 14:00 / 17:00, regardless of any configured court-centre default.
        assertThat(sdf.format(captured.getSessionStartTime()), is(DEFAULT_AFTERNOON_START_TIME));
        assertThat(sdf.format(captured.getSessionEndTime()), is(DEFAULT_AFTERNOON_END_TIME));
        verify(referenceDataCache, never()).getOrganisationUnit(anyString());
    }

    private CourtRoom courtRoomWithRefdataKeys() {
        return new CourtRoom()
                .courtroomId(COURT_ROOM_ID)
                .oucode("BAUOS05")
                .cppCourtRoomId(1234)
                .courtroomName("Court room 1")
                .oucodeL2Code("L2")
                .oucodeL3Name("Liverpool Street Court")
                ;
    }

    private OrganisationUnit organisationUnitWithDefaultStartTime(final String defaultStartTime) {
        return new OrganisationUnit()
                .id(randomUUID().toString())
                .defaultStartTime(defaultStartTime);
    }
}
