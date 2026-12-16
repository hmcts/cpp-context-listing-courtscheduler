package uk.gov.moj.cpp.courtscheduler.repository;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import uk.gov.moj.cpp.courtscheduler.domain.HearingSlotRequestParam;
import uk.gov.moj.cpp.courtscheduler.domain.utils.TimezoneUtils;
import uk.gov.moj.cpp.courtscheduler.persist.entity.AllocatedListing;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * LPT-2770: the optional minAvailableSlots capacity filter on the hearing-slots search. The
 * filter is applied in SQL, so the page and the total must both reflect it.
 *
 * <p>Requests send no isSlotBased unless stated, so the new predicate alone has to keep
 * duration-based sessions out.</p>
 */
class CourtScheduleRepositoryMinAvailableSlotsTest extends AbstractRepositoryTest {

    private static final String PANEL = "ADULT";
    private static final String MAGISTRATES = "MAGISTRATES";
    private static final String CROWN = "CROWN";
    private static final String CROWN_MULTIDAY_SESSION = "AD";
    private static final String CROWN_MULTIDAY_DURATION = "720";
    private static final String OU_CODE = "B01LY00";
    private static final String BUSINESS_TYPE = "APPLS";
    private static final String COURT_HOUSE_NAME = "LPT2770 Court House";
    private static final LocalDate SESSION_DATE = LocalDate.of(2027, 1, 11);
    private static final int MAX_SLOTS = 30;
    private static final int DEFAULT_MIN_AVAILABLE_SLOTS = 25;
    private static final String PAGE_SIZE_TEN = "10";
    private static final String PAGE_ONE = "1";
    private static final String ORIGINAL_ORDER_BY =
            "ORDER BY cs.session_start, cs.court_house_name, cs.court_room_name, cs.court_session, cs.rota_business_type";
    private static final String TIE_BROKEN_ORDER_BY = ORIGINAL_ORDER_BY + ", cs.id";

    @Autowired
    private CourtScheduleRepository courtScheduleRepository;

    @Autowired
    private AllocatedListingRepository allocatedListingRepository;

    @Autowired
    private EntityManager entityManager;

    private int nextCourtRoomId = 1;

    @Test
    void shouldReturnOnlySlotBasedSessionsWithEnoughFreeSlots() { // R1
        final Seed seed = seedR1();

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> result =
                courtScheduleRepository.getCourtSchedules(request(DEFAULT_MIN_AVAILABLE_SLOTS));

        assertEquals(2, result.getKey());
        assertEquals(Set.of(seed.free30(), seed.free25()), idsOf(result));
    }

    @Test
    void shouldCountUnconfirmedHoldsAsTaken() { // R2
        final String sessionE = saveSlotSession(MAX_SLOTS, false);
        bookConfirmed(sessionE, 5);
        bookHolds(sessionE, 3);

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> atTwentyFive =
                courtScheduleRepository.getCourtSchedules(request(DEFAULT_MIN_AVAILABLE_SLOTS));
        assertEquals(0, atTwentyFive.getKey());
        assertTrue(atTwentyFive.getValue().isEmpty());

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> atTwentyTwo =
                courtScheduleRepository.getCourtSchedules(request(22));
        assertEquals(1, atTwentyTwo.getKey());
        assertEquals(sessionE, atTwentyTwo.getValue().get(0).getCourtScheduleId());
        assertEquals(22, atTwentyTwo.getValue().get(0).getAvailableSlots());
    }

    @Test
    void shouldReturnOverbookableSlotSessionRegardlessOfFreeSlots() { // R3
        final String sessionF = saveSlotSession(10, true);
        bookConfirmed(sessionF, 12);
        final CourtSchedule durationOverbookable = courtSchedule(false, MAX_SLOTS);
        durationOverbookable.setIsOverbookingAllowed(true);
        courtScheduleRepository.saveAndFlush(durationOverbookable);

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> result =
                courtScheduleRepository.getCourtSchedules(request(DEFAULT_MIN_AVAILABLE_SLOTS));

        assertEquals(1, result.getKey());
        assertEquals(sessionF, result.getValue().get(0).getCourtScheduleId());
        assertEquals(-2, result.getValue().get(0).getAvailableSlots());
    }

    @Test
    void shouldCountAndPageTheFilteredSet() { // R4
        final List<String> qualifying = seedR4();

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> pageOne =
                courtScheduleRepository.getCourtSchedules(request(DEFAULT_MIN_AVAILABLE_SLOTS, "2", PAGE_ONE));
        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> pageTwo =
                courtScheduleRepository.getCourtSchedules(request(DEFAULT_MIN_AVAILABLE_SLOTS, "2", "2"));

        // LPT-2770: failing sessions sort first and between the qualifying ones, so paging the
        // unfiltered rows and dropping failures afterwards would give different pages
        assertEquals(3, pageOne.getKey());
        assertEquals(qualifying.subList(0, 2), idsInOrder(pageOne));
        assertEquals(3, pageTwo.getKey());
        assertEquals(qualifying.subList(2, 3), idsInOrder(pageTwo));
    }

    @Test
    void shouldLeaveSearchUnchangedWithoutTheParameter() { // R5
        seedR4();
        final String fullSession = saveSlotSession(MAX_SLOTS, false);
        bookConfirmed(fullSession, MAX_SLOTS);

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> result =
                courtScheduleRepository.getCourtSchedules(request(null));

        assertEquals(6, result.getKey());
        assertEquals(6, result.getValue().size());
        assertTrue(idsOf(result).contains(fullSession));
    }

    @Test
    void shouldReturnEmptyWithZeroTotalWhenNothingMatches() { // R6
        final String sessionB = saveSlotSession(MAX_SLOTS, false);
        bookConfirmed(sessionB, 10);

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> result =
                courtScheduleRepository.getCourtSchedules(request(DEFAULT_MIN_AVAILABLE_SLOTS));

        assertEquals(0, result.getKey());
        assertTrue(result.getValue().isEmpty());
    }

    @Test
    void shouldKeepTheFilteredTotalOnAPagePastTheEnd() { // R7
        seedR4();

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> pageThree =
                courtScheduleRepository.getCourtSchedules(request(DEFAULT_MIN_AVAILABLE_SLOTS, "2", "3"));

        assertEquals(3, pageThree.getKey());
        assertTrue(pageThree.getValue().isEmpty());
    }

    @Test
    void shouldStillExcludeDurationBasedSessionsWhenBusinessTypeSent() { // R8
        final Seed seed = seedR1();
        final HearingSlotRequestParam withBusinessType = new HearingSlotRequestParam(PANEL, SESSION_DATE.toString(),
                SESSION_DATE.toString(), null, null, OU_CODE, PAGE_SIZE_TEN, PAGE_ONE, null, null, BUSINESS_TYPE, null,
                null, null, false, null, null, MAGISTRATES, DEFAULT_MIN_AVAILABLE_SLOTS);

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> result =
                courtScheduleRepository.getCourtSchedules(withBusinessType);

        assertEquals(2, result.getKey());
        assertEquals(Set.of(seed.free30(), seed.free25()), idsOf(result));
    }

    /**
     * Behavioural smoke test only: Postgres happens to return these tied rows in id order even
     * without the tie-break, so this cannot fail on the tie-break alone. R9b pins the SQL.
     */
    @Test
    void shouldBreakSortTiesByIdSoEveryRowAppearsOnce() { // R9
        final List<String> ids = new ArrayList<>();
        for (final String suffix : List.of("C", "A", "B")) {
            final CourtSchedule tied = courtSchedule(true, MAX_SLOTS);
            tied.setCourtScheduleId("lpt2770-r9-" + suffix);
            tied.setCourtRoomName("Tied Court Room");
            courtScheduleRepository.saveAndFlush(tied);
            ids.add(tied.getCourtScheduleId());
        }

        final List<String> seen = new ArrayList<>();
        for (final String pageNumber : List.of(PAGE_ONE, "2", "3")) {
            final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> page =
                    courtScheduleRepository.getCourtSchedules(request(DEFAULT_MIN_AVAILABLE_SLOTS, PAGE_ONE, pageNumber));
            assertEquals(3, page.getKey());
            assertEquals(1, page.getValue().size());
            seen.add(page.getValue().get(0).getCourtScheduleId());
        }

        assertEquals(ids.stream().sorted().toList(), seen);
    }

    @Test
    void shouldEndThePageOrderWithIdOnlyWhenTheParameterIsSent() { // R9b
        final String withParameter = orderByClauseOf(pageSqlOf(request(DEFAULT_MIN_AVAILABLE_SLOTS)));
        final String withoutParameter = orderByClauseOf(pageSqlOf(request(null)));

        assertEquals(TIE_BROKEN_ORDER_BY, withParameter);
        // Without the parameter the page SQL keeps its original order, with no id key.
        assertEquals(ORIGINAL_ORDER_BY, withoutParameter);
        assertFalse(withoutParameter.contains("cs.id"));
    }

    @Test
    void shouldApplyTheFilterOnTheMultidayDiscoveryPath() { // R11
        final String roomId = "lpt2770-r11-room";
        final String monday = saveSlotSessionOn(SESSION_DATE, roomId);
        final String tuesday = saveSlotSessionOn(SESSION_DATE.plusDays(1), roomId);
        bookConfirmed(tuesday, 10);

        // 20 free on Tuesday: both days pass at 20, so the room has a two-day run.
        assertEquals(Set.of(monday, tuesday), idsOf(courtScheduleRepository.getMultidayHearingSlotCandidates(
                multidayRequest(null, 20), 2)));
        assertEquals(Set.of(monday, tuesday), idsOf(courtScheduleRepository.getMultidayHearingSlotCandidates(
                multidayRequest(BUSINESS_TYPE, 20), 2)));
        // At 25 Tuesday drops out in the discovery SQL, so no run is left.
        assertTrue(courtScheduleRepository.getMultidayHearingSlotCandidates(
                multidayRequest(null, DEFAULT_MIN_AVAILABLE_SLOTS), 2).isEmpty());
        assertTrue(courtScheduleRepository.getMultidayHearingSlotCandidates(
                multidayRequest(BUSINESS_TYPE, DEFAULT_MIN_AVAILABLE_SLOTS), 2).isEmpty());
    }

    /**
     * LPT-2770: a CROWN multi-day search (over 360 minutes) with a businessType is forced to
     * duration-based AD sessions; the capacity filter only admits slot-based ones, so nothing can
     * match. Run with the request the service builds, against consecutive slot-based AD sessions
     * that would qualify on capacity alone.
     */
    @Test
    void shouldFindNothingForACrownMultidaySearchWithBusinessType() { // R12
        final String roomId = "lpt2770-r12-room";
        final String monday = saveCrownSlotAdSessionOn(SESSION_DATE, roomId);
        final String tuesday = saveCrownSlotAdSessionOn(SESSION_DATE.plusDays(1), roomId);

        // Control: without the forced isSlotBased=false the two sessions form a two-day run.
        assertEquals(Set.of(monday, tuesday), idsOf(courtScheduleRepository.getMultidayHearingSlotCandidates(
                crownMultidayRequest(null), 2)));

        final HearingSlotRequestParam forced = crownMultidayRequest(false);
        assertTrue(courtScheduleRepository.getMultidayHearingSlotCandidates(forced, 2).isEmpty());
        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> result =
                courtScheduleRepository.getCourtSchedules(forced);
        assertEquals(0, result.getKey());
        assertTrue(result.getValue().isEmpty());
    }

    /** The service's multi-day CROWN request: 720 minutes, AD sessions, a businessType, capacity 1. */
    private static HearingSlotRequestParam crownMultidayRequest(final Boolean isSlotBased) {
        return new HearingSlotRequestParam(PANEL, SESSION_DATE.toString(), SESSION_DATE.plusDays(1).toString(),
                null, null, OU_CODE, PAGE_SIZE_TEN, PAGE_ONE, null, null, BUSINESS_TYPE, CROWN_MULTIDAY_SESSION,
                isSlotBased, null, false, CROWN_MULTIDAY_DURATION, null, CROWN, 1);
    }

    /** A slot-based CROWN AD session with every slot free, on the given date in the given court room. */
    private String saveCrownSlotAdSessionOn(final LocalDate sessionDate, final String courtRoomId) {
        final CourtSchedule schedule = courtSchedule(true, MAX_SLOTS, sessionDate, courtRoomId);
        schedule.setJurisdiction(CROWN);
        schedule.setCourtSession(CROWN_MULTIDAY_SESSION);
        courtScheduleRepository.saveAndFlush(schedule);
        return schedule.getCourtScheduleId();
    }

    @Test
    void shouldCountNullDurationRowsAsTaken() { // R10
        final String sessionH = saveSlotSession(MAX_SLOTS, false);
        bookConfirmed(sessionH, 5);
        entityManager.createNativeQuery("INSERT INTO allocated_listings (id, court_schedule_id, hearing_id, oucode,"
                        + " court_room_id, hearing_start_time) VALUES (:id, :csId, :hearingId, :ouCode, 1, :start)")
                .setParameter("id", randomUUID().toString())
                .setParameter("csId", sessionH)
                .setParameter("hearingId", randomUUID().toString())
                .setParameter("ouCode", OU_CODE)
                .setParameter("start", hearingStart())
                .executeUpdate();

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> atTwentyFive =
                courtScheduleRepository.getCourtSchedules(request(DEFAULT_MIN_AVAILABLE_SLOTS));
        assertEquals(0, atTwentyFive.getKey());
        assertTrue(atTwentyFive.getValue().isEmpty());

        final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> atTwentyFour =
                courtScheduleRepository.getCourtSchedules(request(24));
        assertEquals(1, atTwentyFour.getKey());
        assertEquals(sessionH, atTwentyFour.getValue().get(0).getCourtScheduleId());
        // The projection counts COUNT(duration), so it reads one higher than the filter's COUNT(*).
        assertEquals(25, atTwentyFour.getValue().get(0).getAvailableSlots());
    }

    /** Ids of the R1 sessions that should pass a threshold of 25. */
    private record Seed(String free30, String free25) {
    }

    private Seed seedR1() {
        final String free30 = saveSlotSession(MAX_SLOTS, false);
        final String free20 = saveSlotSession(MAX_SLOTS, false);
        bookConfirmed(free20, 10);
        final String free25 = saveSlotSession(MAX_SLOTS, false);
        bookConfirmed(free25, 5);
        courtScheduleRepository.saveAndFlush(courtSchedule(false, MAX_SLOTS)); // duration-based, plenty free
        return new Seed(free30, free25);
    }

    /**
     * Three sessions that qualify at 25 and two that do not, saved (so sorted by court room name)
     * as fail, qualify, fail, qualify, qualify; returns the three qualifying ones in sort order.
     */
    private List<String> seedR4() {
        bookConfirmed(saveSlotSession(MAX_SLOTS, false), 10);
        final String free30A = saveSlotSession(MAX_SLOTS, false);
        bookConfirmed(saveSlotSession(MAX_SLOTS, false), 6);
        final String free30B = saveSlotSession(MAX_SLOTS, false);
        final String free25 = saveSlotSession(MAX_SLOTS, false);
        bookConfirmed(free25, 5);
        return List.of(free30A, free30B, free25);
    }

    private static List<String> idsInOrder(
            final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> result) {
        return result.getValue().stream()
                .map(uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule::getCourtScheduleId)
                .toList();
    }

    private static Set<String> idsOf(
            final Pair<Integer, List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule>> result) {
        return idsOf(result.getValue());
    }

    private static Set<String> idsOf(final List<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule> schedules) {
        return schedules.stream()
                .map(uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule::getCourtScheduleId)
                .collect(Collectors.toSet());
    }

    /**
     * LPT-2770: the page SQL as getCourtSchedules sends it for this request, captured from a mock
     * EntityManager instead of calling the private builder reflectively (PMD AvoidAccessibilityAlteration).
     */
    private static String pageSqlOf(final HearingSlotRequestParam requestParam) {
        final EntityManager capturing = mock(EntityManager.class);
        final Query countQuery = mock(Query.class);
        final Query pageQuery = mock(Query.class);
        when(capturing.createNativeQuery(anyString())).thenReturn(countQuery);
        when(countQuery.getSingleResult()).thenReturn(0);
        when(capturing.createNativeQuery(anyString(), anyString())).thenReturn(pageQuery);
        when(pageQuery.getResultList()).thenReturn(List.of());
        final CourtScheduleRepositoryImpl impl = new CourtScheduleRepositoryImpl();
        impl.entityManager = capturing;

        impl.getCourtSchedules(requestParam);

        final ArgumentCaptor<String> pageSql = ArgumentCaptor.forClass(String.class);
        verify(capturing).createNativeQuery(pageSql.capture(), anyString());
        return pageSql.getValue();
    }

    /** From the last ORDER BY up to LIMIT, whitespace collapsed. */
    private static String orderByClauseOf(final String sql) {
        final int start = sql.lastIndexOf("ORDER BY");
        final int end = sql.indexOf("LIMIT", start);
        return sql.substring(start, end).replaceAll("\\s+", " ").trim();
    }

    /** Two-day multi-day search over SESSION_DATE and the next day, with no isSlotBased. */
    private static HearingSlotRequestParam multidayRequest(final String businessType, final int minAvailableSlots) {
        return new HearingSlotRequestParam(PANEL, SESSION_DATE.toString(), SESSION_DATE.plusDays(1).toString(),
                null, null, OU_CODE, PAGE_SIZE_TEN, PAGE_ONE, null, null, businessType, null, null, null, false,
                null, null, MAGISTRATES, minAvailableSlots);
    }

    /** A slot-based session on the given date in the given court room. */
    private String saveSlotSessionOn(final LocalDate sessionDate, final String courtRoomId) {
        final CourtSchedule schedule = courtSchedule(true, MAX_SLOTS, sessionDate, courtRoomId);
        courtScheduleRepository.saveAndFlush(schedule);
        return schedule.getCourtScheduleId();
    }

    private static HearingSlotRequestParam request(final Integer minAvailableSlots) {
        return request(minAvailableSlots, PAGE_SIZE_TEN, PAGE_ONE);
    }

    private static HearingSlotRequestParam request(final Integer minAvailableSlots, final String pageSize,
                                                   final String pageNumber) {
        return new HearingSlotRequestParam(PANEL, SESSION_DATE.toString(), SESSION_DATE.toString(), null, null,
                OU_CODE, pageSize, pageNumber, null, null, null, null, null, null, false, null, null, MAGISTRATES,
                minAvailableSlots);
    }

    private String saveSlotSession(final int maxSlots, final boolean overbookingAllowed) {
        final CourtSchedule schedule = courtSchedule(true, maxSlots);
        schedule.setIsOverbookingAllowed(overbookingAllowed);
        courtScheduleRepository.saveAndFlush(schedule);
        return schedule.getCourtScheduleId();
    }

    private void bookConfirmed(final String courtScheduleId, final int count) {
        for (int i = 0; i < count; i++) {
            final AllocatedListing listing = allocatedListing(courtScheduleId);
            listing.setHearingId(randomUUID().toString());
            allocatedListingRepository.saveAndFlush(listing);
        }
    }

    private void bookHolds(final String courtScheduleId, final int count) {
        for (int i = 0; i < count; i++) {
            final AllocatedListing hold = allocatedListing(courtScheduleId);
            hold.setBookingId(randomUUID().toString());
            hold.setSource("RESERVE_UNCONFIRMED_SLOT");
            hold.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
            allocatedListingRepository.saveAndFlush(hold);
        }
    }

    private static AllocatedListing allocatedListing(final String courtScheduleId) {
        final AllocatedListing listing = new AllocatedListing();
        listing.setId(randomUUID().toString());
        listing.setCourtScheduleId(courtScheduleId);
        listing.setCourtRoomId(1);
        listing.setHearingStartTime(hearingStart());
        listing.setDuration(1);
        listing.setOucode(OU_CODE);
        listing.setRotaBusinessType(BUSINESS_TYPE);
        listing.setSource("DEFAULT");
        return listing;
    }

    private static Instant hearingStart() {
        return SESSION_DATE.atTime(10, 0).atZone(ZoneId.of("UTC")).toInstant();
    }

    /** A MAGISTRATES session on SESSION_DATE in its own court room, so the unique index never trips. */
    private CourtSchedule courtSchedule(final boolean slotBased, final int maxSlots) {
        final String courtRoomId = String.valueOf(nextCourtRoomId);
        nextCourtRoomId++;
        return courtSchedule(slotBased, maxSlots, SESSION_DATE, courtRoomId);
    }

    private static CourtSchedule courtSchedule(final boolean slotBased, final int maxSlots,
                                               final LocalDate sessionDate, final String courtRoomId) {
        final CourtSchedule schedule = new CourtSchedule();
        schedule.setCourtScheduleId(randomUUID().toString());
        schedule.setSlotBased(slotBased);
        schedule.setOuCode(OU_CODE);
        schedule.setCourtRoomId(courtRoomId);
        schedule.setBusinessType(BUSINESS_TYPE);
        schedule.setSessionDate(sessionDate);
        schedule.setCourtSession("AM");
        schedule.setActive(true);
        schedule.setCourtRoomNumber(1);
        schedule.setCourtHouseName(COURT_HOUSE_NAME);
        schedule.setCourtRoomName("Court Room " + courtRoomId);
        schedule.setOperationalUnit(OU_CODE);
        schedule.setPanel(PANEL);
        schedule.setMaxSlots(maxSlots);
        schedule.setMaxDuration(240);
        schedule.setAvailableSlots(maxSlots);
        schedule.setAvailableDuration(240);
        schedule.setCourtHouseId("CH" + OU_CODE);
        schedule.setSupportAdSplit(false);
        schedule.setIsOverbookingAllowed(false);
        schedule.setIsDraft(false);
        schedule.setMaxAdMorningDuration(0);
        schedule.setMaxAdAfternoonDuration(0);
        schedule.setJurisdiction(MAGISTRATES);
        final Instant now = Instant.now();
        schedule.setCreatedOn(now);
        schedule.setUpdatedOn(now);
        schedule.setSessionStartTime(LocalDateTime.of(sessionDate, LocalTime.of(9, 0)).atZone(ZoneId.systemDefault()).toInstant());
        schedule.setSessionEndTime(LocalDateTime.of(sessionDate, LocalTime.of(13, 0)).atZone(ZoneId.systemDefault()).toInstant());
        schedule.setNationalBreakTime(TimezoneUtils.calculateNationalBreakTime(sessionDate).toInstant());
        schedule.setListingProfileId(randomUUID().toString());
        return schedule;
    }
}
