package uk.gov.moj.cpp.courtscheduler.api.service;

import static java.lang.Integer.parseInt;

import uk.gov.moj.cpp.courtscheduler.common.converter.ListToJsonArrayConverter;
import uk.gov.moj.cpp.courtscheduler.common.utils.SessionAvailability;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule;
import uk.gov.moj.cpp.courtscheduler.domain.HearingSlotRequestParam;
import uk.gov.moj.cpp.courtscheduler.domain.RequestParameterConstant;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonObject;

import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
@org.springframework.transaction.annotation.Transactional
public class SlotsSearchService {
    private static final Logger LOGGER = LoggerFactory.getLogger(SlotsSearchService.class);
    private static final int FULL_DAY_DURATION_MINS = HearingSlotRequestParam.FULL_DAY_DURATION_MINS;
    private static final String UNPAGINATED_PAGE_SIZE = "10000";
    // SPRDT-1276: a CROWN search for more than a full day can only ever be satisfied by whole,
    // duration-based days, so the caller's session filters are not a preference to honour — they
    // are noise. AM/PM sessions and slot-based sessions are structurally incapable of holding a
    // multi-day hearing, and letting them through is what put AM sessions in the 720-minute
    // response. Both values are forced, whatever the caller sent (including nothing at all,
    // which previously meant "no court_session predicate" rather than "AD only").
    private static final String MULTIDAY_COURT_SESSION = "AD";
    private static final boolean MULTIDAY_IS_SLOT_BASED = false;

    @Inject
    private CourtScheduleRepository courtScheduleRepository;

    // LPT-2770: count and page read one snapshot. Must be called from outside this class,
    // through the Spring proxy, or the annotation does not apply.
    @org.springframework.transaction.annotation.Transactional(readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public JsonObject searchWithMinAvailableSlots(final HearingSlotRequestParam hearingSlotRequestParam) {
        return search(hearingSlotRequestParam);
    }

    public JsonObject search(final HearingSlotRequestParam hearingSlotRequestParam) {

        // LPT-2770: isSlotBased=false asks for no slot-based sessions; the filter returns only those
        if (hearingSlotRequestParam.minAvailableSlots() != null
                && Boolean.FALSE.equals(hearingSlotRequestParam.isSlotBased())) {
            return Json.createObjectBuilder()
                    .add(RequestParameterConstant.RESULTS.getLabel(), 0)
                    .add(RequestParameterConstant.PAGE_COUNT.getLabel(), 0)
                    .add(RequestParameterConstant.HEARING_SLOTS.getLabel(), Json.createArrayBuilder())
                    .build();
        }

        final Pair<Integer, List<CourtSchedule>> courtSchedules;

        if (isMultidayCrownSearch(hearingSlotRequestParam)) {
            courtSchedules = getMultidayCourtSchedules(hearingSlotRequestParam);
        } else {
            courtSchedules = getCourtSchedules(hearingSlotRequestParam);
        }

        final long resultsCount = courtSchedules.getKey();
        int pageSize = parseInt(hearingSlotRequestParam.pageSize());
        if (pageSize <= 0) {
            pageSize = 1;
        }
        final ListToJsonArrayConverter<CourtSchedule> listToJsonArrayConverter = new ListToJsonArrayConverter<>();

        final List<CourtSchedule> hearingSlots = courtSchedules.getValue();
        CourtScheduleRoomSanitiser.stripCourtRoomFromDraftSessions(hearingSlots);

        return Json.createObjectBuilder()
                .add(RequestParameterConstant.RESULTS.getLabel(), resultsCount)
                .add(RequestParameterConstant.PAGE_COUNT.getLabel(), toPageCount(resultsCount, pageSize))
                .add(RequestParameterConstant.HEARING_SLOTS.getLabel(),
                        listToJsonArrayConverter.convert(hearingSlots))
                .build();
    }

    public Pair<Integer, List<CourtSchedule>> getCourtSchedules(final HearingSlotRequestParam hearingSlotRequestParam) {
        final   long startCourtScheduleQuery = System.nanoTime();
        final Pair<Integer, List<CourtSchedule>> courtSchedules = courtScheduleRepository.getCourtSchedules(hearingSlotRequestParam);
        final long endCourtScheduleQuery = System.nanoTime();
        LOGGER.info("PRF: Time taken for validation : {}", (endCourtScheduleQuery - startCourtScheduleQuery) / 1_000_000);

        final long startFiltering = System.nanoTime();
        // LPT-2770: with minAvailableSlots the SQL has already applied capacity to the page and the count
        final List<CourtSchedule> capacityFiltered = hearingSlotRequestParam.minAvailableSlots() == null
                ? overbookingFilter(courtSchedules.getValue(), hearingSlotRequestParam.showOverbookedSlots(),
                        hearingSlotRequestParam.duration())
                : courtSchedules.getValue();
        final List<CourtSchedule> filteredCourtSchedules = deduplicateSchedules(capacityFiltered);

        final long endFiltering = System.nanoTime();
        LOGGER.info("PRF: Time taken for filtering : {}", (endFiltering - startFiltering) / 1_000_000);
        return Pair.of(courtSchedules.getKey(), filteredCourtSchedules);
    }
    /* package */ boolean isMultidayCrownSearch(final HearingSlotRequestParam param) {
        // Single definition, shared with the viewstore query builder — the two must not be able
        // to disagree about which searches get the forced AD / duration-based session filters.
        return param.isCrownMultiDaySearch();
    }

    /* package */ Pair<Integer, List<CourtSchedule>> getMultidayCourtSchedules(final HearingSlotRequestParam requestParam) {
        final int duration = parseInt(requestParam.duration());
        final int daysNeeded = (int) Math.ceil(duration / (double) FULL_DAY_DURATION_MINS);

        LOGGER.info("Multiday CROWN search: duration={}, daysNeeded={}, courtSession forced {}->{}, isSlotBased forced {}->{}",
                duration, daysNeeded, requestParam.courtSession(), MULTIDAY_COURT_SESSION,
                requestParam.isSlotBased(), MULTIDAY_IS_SLOT_BASED);

        // Extend end date to account for weekends within the multiday window.
        // +1 extra day ensures sessions on the last look-ahead day are included: the DB query uses
        // session_start (TIMESTAMP) BETWEEN :sessionStart AND :sessionEnd where LocalDate binds as
        // midnight, so a session on extendedEndDate at 09:00 would be excluded without the extra day.
        final LocalDate originalEndDate = LocalDate.parse(requestParam.sessionEndDate());
        final int weekendBuffer = 2 * ((daysNeeded / 5) + 1);
        final String extendedEndDate = originalEndDate.plusDays(daysNeeded + weekendBuffer).toString();

        // Fetch all schedules in extended date range (unpaginated) to check consecutive availability.
        // courtSession/isSlotBased are overridden here rather than passed through — see the
        // MULTIDAY_* constants.
        final HearingSlotRequestParam unpaginatedRequest = new HearingSlotRequestParam(
                requestParam.panel(), requestParam.sessionStartDate(), extendedEndDate,
                requestParam.exactHearingStartDateTime(), requestParam.oucodeL2Code(), requestParam.ouCode(),
                UNPAGINATED_PAGE_SIZE, "1",
                requestParam.courtRoomId(), requestParam.courtRoomNumber(), requestParam.businessType(),
                MULTIDAY_COURT_SESSION, MULTIDAY_IS_SLOT_BASED, requestParam.hearingStartTime(),
                requestParam.showOverbookedSlots(),
                requestParam.duration(), requestParam.status(), requestParam.jurisdiction(),
                requestParam.minAvailableSlots()); // LPT-2770: carried, so the forced is_slot_based=false finds nothing

        // Discover viable rooms first, then load their full schedule rows.
        final List<CourtSchedule> candidates = courtScheduleRepository
                .getMultidayHearingSlotCandidates(unpaginatedRequest, daysNeeded);

        final List<CourtSchedule> filtered = overbookingFilter(candidates,
                requestParam.showOverbookedSlots(), String.valueOf(FULL_DAY_DURATION_MINS));

        final List<CourtSchedule> dedupSchedules = deduplicateSchedules(filtered);

        final List<CourtSchedule> multidayResults = filterForMultidayAvailability(dedupSchedules, daysNeeded,
                requestParam.showOverbookedSlots());

        // Look-ahead days validate availability but are not response dates.
        multidayResults.removeIf(cs -> cs.getSessionDate().isAfter(originalEndDate));

        final int pageSize = Math.max(1, parseInt(requestParam.pageSize()));
        final int pageNumber = Math.max(1, parseInt(requestParam.pageNumber()));
        final int fromIndex = Math.min((pageNumber - 1) * pageSize, multidayResults.size());
        final int toIndex = Math.min(fromIndex + pageSize, multidayResults.size());

        final List<CourtSchedule> paginatedResults = new ArrayList<>(multidayResults.subList(fromIndex, toIndex));

        LOGGER.info("Multiday search: total valid start dates={}, returning page {} (pageSize={})",
                multidayResults.size(), pageNumber, pageSize);

        return Pair.of(multidayResults.size(), paginatedResults);
    }
    @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops")
    // Each courtroom group needs its own independent dateMap accumulator - it cannot be
    // hoisted or reused across groups without mixing dates from different rooms.
    /* package */ List<CourtSchedule> filterForMultidayAvailability(final List<CourtSchedule> schedules, final int daysNeeded,
                                                      final boolean showOverbookedSlots) {
        // Group by courtRoomId + businessType + ouCode - consecutive days must share all three
        final Map<String, List<CourtSchedule>> byCourtRoom = schedules.stream()
                .filter(cs -> cs.getSessionDate() != null && cs.getCourtRoomId() != null)
                .collect(Collectors.groupingBy(this::buildGroupingKey));

        final List<CourtSchedule> validStartDates = new ArrayList<>();

        for (final List<CourtSchedule> roomSchedules : byCourtRoom.values()) {
            roomSchedules.sort(Comparator.comparing(CourtSchedule::getSessionDate));

            final Map<LocalDate, CourtSchedule> dateMap = new LinkedHashMap<>();
            for (final CourtSchedule cs : roomSchedules) {
                dateMap.merge(cs.getSessionDate(), cs, SlotsSearchService::preferNonOverbooking);
            }

            // dateMap holds exactly one CourtSchedule per date: the winner of the merge above (the
            // non-overbooking one). Iterating its values visits only those winners, in date order
            // because roomSchedules was sorted before the merge.
            for (final CourtSchedule cs : dateMap.values()) {
                if (isValidMultidayStart(cs.getSessionDate(), dateMap, daysNeeded, showOverbookedSlots)) {
                    validStartDates.add(cs);
                }
            }
        }

        validStartDates.sort(Comparator.comparing(CourtSchedule::getSessionDate)
                .thenComparing(CourtSchedule::getCourtHouseName, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(CourtSchedule::getCourtRoomNumber, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(CourtSchedule::getCourtRoomName, Comparator.nullsLast(Comparator.naturalOrder())));
        return validStartDates;
    }

    private boolean isValidMultidayStart(final LocalDate startDate, final Map<LocalDate, CourtSchedule> dateMap, final int daysNeeded,
                                  final boolean showOverbookedSlots) {
        LocalDate currentDate = startDate;
        for (int day = 0; day < daysNeeded; day++) {
            if (day > 0) {
                currentDate = SessionAvailability.getNextBusinessDay(currentDate);
            }
            final CourtSchedule daySchedule = dateMap.get(currentDate);
            if (daySchedule == null) {
                return false;
            }
            // When showOverbookedSlots is true, include sessions regardless of capacity.
            if (!showOverbookedSlots
                    && !daySchedule.getOverbookingAllowed()
                    && SessionAvailability.getEffectiveAvailableDuration(daySchedule) < FULL_DAY_DURATION_MINS) {
                return false;
            }
        }
        return true;
    }

    private String buildGroupingKey(final CourtSchedule cs) {
        return cs.getCourtRoomId() + "|" + cs.getBusinessType() + "|" + cs.getOuCode();
    }

    private static CourtSchedule preferNonOverbooking(final CourtSchedule existing, final CourtSchedule incoming) {
        return existing.getOverbookingAllowed() ? incoming : existing;
    }

    private List<CourtSchedule> deduplicateSchedules(final List<CourtSchedule> schedules) {
        final Map<String, CourtSchedule> result = new LinkedHashMap<>();
        for (final CourtSchedule courtSchedule : schedules) {
            final CourtSchedule existing = result.get(courtSchedule.getCourtScheduleId());
            if (existing != null) {
                existing.getJudiciaries().addAll(courtSchedule.getJudiciaries());
            } else {
                courtSchedule.setMinHearingTime(null);
                courtSchedule.setMaxHearingTime(null);
                result.put(courtSchedule.getCourtScheduleId(), courtSchedule);
            }
        }
        return new ArrayList<>(result.values());
    }

    private List<CourtSchedule> overbookingFilter(final List<CourtSchedule> courtSchedules,
                                                  final boolean showoverbookedSlots, final String duration) {
        final List<CourtSchedule> overbookingFilteredSchedules = new ArrayList<>();
        final int durationInt = parseDuration(duration);
        for (final CourtSchedule courtSchedule : courtSchedules) {
            if (courtSchedule.getOverbookingAllowed() || showoverbookedSlots || hasAvailableCapacity(courtSchedule, durationInt)) {
                overbookingFilteredSchedules.add(courtSchedule);
            }
        }
        return overbookingFilteredSchedules;
    }

    private boolean hasAvailableCapacity(final CourtSchedule courtSchedule, final int durationInt) {
        if (courtSchedule.getSlotBased()) {
            return courtSchedule.getTotalBooked() < courtSchedule.getMaxSlots();
        }
        return SessionAvailability.getEffectiveAvailableDuration(courtSchedule) >= durationInt;
    }

    private static int parseDuration(final String duration) {
        return duration == null || duration.isEmpty() ? 2 : parseInt(duration);
    }

    private long toPageCount(final long totalCount, final Integer pageSize) {
        return (long) Math.ceil((double) totalCount / pageSize);
    }
}