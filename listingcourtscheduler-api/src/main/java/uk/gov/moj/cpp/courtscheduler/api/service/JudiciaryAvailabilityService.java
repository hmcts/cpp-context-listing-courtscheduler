package uk.gov.moj.cpp.courtscheduler.api.service;

import static java.util.UUID.randomUUID;

import uk.gov.moj.cpp.courtscheduler.openapi.model.AddJudiciaryAvailabilityRuleRequest;
import uk.gov.moj.cpp.courtscheduler.domain.AvailabilityDayOfWeek;
import uk.gov.moj.cpp.courtscheduler.openapi.model.DeleteJudiciaryAvailabilityRuleRequest;
import uk.gov.moj.cpp.courtscheduler.domain.DateSessionType;
import uk.gov.moj.cpp.courtscheduler.openapi.model.UpdateJudiciaryAvailabilityRuleRequest;
import uk.gov.moj.cpp.courtscheduler.openapi.model.FindJudiciaryAvailabilityRequest;
import uk.gov.moj.cpp.courtscheduler.openapi.model.FindJudiciaryAvailabilityResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.FindJudiciaryAvailabilityRuleResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.FindJudiciaryAvailabilityRuleRequest;
import uk.gov.moj.cpp.courtscheduler.openapi.model.GetJudiciaryAvailabilityRuleRequest;
import uk.gov.moj.cpp.courtscheduler.openapi.model.GetJudiciaryAvailabilityRuleResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.JudiciaryAvailabilityRuleDetails;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Judiciary;
import uk.gov.moj.cpp.courtscheduler.openapi.model.JudiciaryAvailabilityRuleResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.JudiciaryUnavailability;
import uk.gov.moj.cpp.courtscheduler.domain.UnavailabilityReason;
import uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryAvailabilityRule;
import uk.gov.moj.cpp.courtscheduler.domain.SessionType;
import uk.gov.moj.cpp.courtscheduler.repository.JudiciaryAvailabilityRuleRepository;
// (removed) Requester replaced by Spring CommonPlatformQueryClient
import uk.gov.moj.cpp.courtscheduler.common.service.ReferenceDataService;

import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.ADDING_UNAVAILABILITY_WOULD_AFFECT_SESSIONS;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.CANNOT_DELETE_ITINERARY_IN_USE;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.CHANGING_END_DATE_FROM_TO_WOULD_AFFECT;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.DATE_RANGE_MUST_BE_3_YEARS_OR_LESS;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.END_DATE_MUST_BE_IN_FUTURE;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.JUDICIARY_ALREADY_ASSIGNED_DURING_DATES;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.NEW_END_DATE_MUST_BE_IN_FUTURE;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.NEW_START_DATE_MUST_BE_IN_FUTURE;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.RULE_ID_REQUIRED;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.RULE_ID_REQUIRED_FOR_UPDATE;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.RULE_NOT_FOUND;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.START_DATE_MUST_BE_IN_FUTURE;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.UNAVAILABILITY_DATES_CANNOT_OVERLAP;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.UNAVAILABILITY_END_DATE_MUST_BE_BETWEEN;
import static uk.gov.moj.cpp.courtscheduler.api.JudiciaryAvailabilityValidationMessages.UNAVAILABILITY_START_DATE_MUST_BE_BETWEEN;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.owasp.encoder.Encode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
@org.springframework.transaction.annotation.Transactional
public class JudiciaryAvailabilityService {

    private static final Logger LOGGER = LoggerFactory.getLogger(JudiciaryAvailabilityService.class.getName());

    private static final int MAX_DATE_RANGE_YEARS = 3;
    public static final String JUDICIARY_AVAILABILITY_RULE_WITH_ID_NOT_FOUND = "Judiciary availability rule with id {} not found";

    @Inject
    private JudiciaryAvailabilityRuleRepository repository;
    @Inject
    private ReferenceDataService referenceDataService;
    @Inject
    private EntityManager entityManager;
    @Inject
    private uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleJudiciaryRepository courtScheduleJudiciaryRepository;

    public void addJudiciaryAvailabilityRule(final AddJudiciaryAvailabilityRuleRequest request) {
        LOGGER.info("Adding judiciary availability rule: {}", Encode.forJava(String.valueOf(request)));

        final JudiciaryAvailabilityRule entity = new JudiciaryAvailabilityRule();
        entity.setId(randomUUID().toString());

        populateEntityFields(entity, toDetails(request));
        entity.setRepeatDays(convertRepeatDaysToEntity(request.getRepeatDays()));
        entity.setUnavailabilities(convertUnavailabilitiesToEntity(request.getUnavailabilities(), entity));

        repository.save(entity);
        LOGGER.info("Saved judiciary availability rule with id: {} and {} unavailabilities",
                entity.getId(), entity.getUnavailabilities().size());
    }

    public List<String> updateJudiciaryAvailabilityRule(final UpdateJudiciaryAvailabilityRuleRequest request) {
        LOGGER.info("Updating judiciary availability rule: {}", Encode.forJava(String.valueOf(request)));

        if (request.getRuleId() == null || request.getRuleId().isEmpty()) {
            throw new IllegalArgumentException("Rule ID is required for update");
        }

        final JudiciaryAvailabilityRule entity = repository.findById(request.getRuleId()).orElse(null);
        if (entity == null) {
            LOGGER.warn(JUDICIARY_AVAILABILITY_RULE_WITH_ID_NOT_FOUND, Encode.forJava(request.getRuleId()));
            throw new IllegalArgumentException(RULE_NOT_FOUND);
        }

        final String oldJudiciaryId = entity.getJudiciaryId();
        final LocalDate oldFromDate = entity.getFromDate();
        final LocalDate oldToDate = entity.getToDate();

        populateEntityFields(entity, toDetails(request));

        // Update repeat days (required field - always initialized)
        entity.getRepeatDays().clear();
        entity.getRepeatDays().addAll(convertRepeatDaysToEntity(request.getRepeatDays()));

        // Build index of existing unavailabilities by date-range key for in-place merging
        final Map<String, uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability> existingByPeriod =
                entity.getUnavailabilities() == null || entity.getUnavailabilities().isEmpty()
                        ? Map.of()
                        : entity.getUnavailabilities().stream()
                                .filter(u -> u.getFromDate() != null && u.getToDate() != null)
                                .collect(Collectors.toMap(
                                        u -> u.getFromDate() + "_" + u.getToDate(),
                                        u -> u,
                                        (a, b) -> a));

        // Merge: preserve existing entries in-place, create entities for new periods only
        final List<uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability> mergedUnavailabilities =
                new ArrayList<>();
        final List<JudiciaryUnavailability> newlyAddedUnavailabilities = new ArrayList<>();

        if (request.getUnavailabilities() != null) {
            for (final JudiciaryUnavailability wireEntry : request.getUnavailabilities()) {
                if (wireEntry.getStartDate() != null && wireEntry.getEndDate() != null) {
                    final String periodKey = wireEntry.getStartDate() + "_" + wireEntry.getEndDate();
                    final uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability existingEntry =
                            existingByPeriod.get(periodKey);
                    if (existingEntry != null) {
                        // Existing period — update reason in place (preserves ID and audit timestamps)
                        existingEntry.setReason(wireEntry.getReason() == null ? null
                                : UnavailabilityReason.valueOf(wireEntry.getReason()));
                        mergedUnavailabilities.add(existingEntry);
                    } else {
                        // New period — create entity and queue for deactivation
                        mergedUnavailabilities.add(newUnavailabilityEntity(wireEntry, entity));
                        newlyAddedUnavailabilities.add(wireEntry);
                    }
                }
            }
        }

        // Replace collection: JPA orphan removal deletes entries absent from mergedUnavailabilities
        if (entity.getUnavailabilities() == null) {
            entity.setUnavailabilities(mergedUnavailabilities);
        } else {
            entity.getUnavailabilities().clear();
            entity.getUnavailabilities().addAll(mergedUnavailabilities);
        }

        repository.save(entity);
        LOGGER.info("Updated judiciary availability rule with id: {} and {} unavailabilities",
                entity.getId(), entity.getUnavailabilities().size());

        // Find court schedules now outside the judge's availability and deactivate the assignment
        final List<String> affectedCourtScheduleIds = new ArrayList<>();
        final LocalDate newFromDate = request.getStartDate();
        final LocalDate newToDate = request.getEndDate();
        if (oldFromDate != null && newFromDate != null && newFromDate.isAfter(oldFromDate)) {
            affectedCourtScheduleIds.addAll(courtScheduleJudiciaryRepository
                    .findCourtScheduleIdsByJudiciaryAndDateRange(oldJudiciaryId, oldFromDate, newFromDate.minusDays(1)));
        }
        if (oldToDate != null && newToDate != null && newToDate.isBefore(oldToDate)) {
            affectedCourtScheduleIds.addAll(courtScheduleJudiciaryRepository
                    .findCourtScheduleIdsByJudiciaryAndDateRange(oldJudiciaryId, newToDate.plusDays(1), oldToDate));
        }

        // Deactivate court schedules that fall within newly added unavailability periods
        for (final JudiciaryUnavailability unavailability : newlyAddedUnavailabilities) {
            affectedCourtScheduleIds.addAll(courtScheduleJudiciaryRepository
                    .findCourtScheduleIdsByJudiciaryAndDateRange(
                            oldJudiciaryId, unavailability.getStartDate(), unavailability.getEndDate()));
        }

        final List<String> distinct = affectedCourtScheduleIds.stream().distinct().toList();
        if (!distinct.isEmpty()) {
            LOGGER.info("Deactivating judiciary {} from {} court schedule(s) now outside the updated availability window",
                    Encode.forJava(oldJudiciaryId), distinct.size());
            courtScheduleJudiciaryRepository.deactivateJudiciaryFromCourtSchedules(oldJudiciaryId, distinct, Instant.now());
        }
        return distinct;
    }

    public List<String> deleteJudiciaryAvailabilityRule(final DeleteJudiciaryAvailabilityRuleRequest request) {
        LOGGER.info("Deleting judiciary availability rule: {}", Encode.forJava(String.valueOf(request)));

        final JudiciaryAvailabilityRule entity = repository.findById(request.getRuleId()).orElse(null);
        if (entity == null) {
            LOGGER.warn(JUDICIARY_AVAILABILITY_RULE_WITH_ID_NOT_FOUND, Encode.forJava(request.getRuleId()));
            throw new IllegalArgumentException(RULE_NOT_FOUND);
        }

        final String judiciaryId = entity.getJudiciaryId();
        final LocalDate fromDate = entity.getFromDate();
        final LocalDate toDate = entity.getToDate();

        final List<String> affectedCourtScheduleIds = fromDate != null && toDate != null
                ? new ArrayList<>(courtScheduleJudiciaryRepository
                        .findCourtScheduleIdsByJudiciaryAndDateRange(judiciaryId, fromDate, toDate))
                : new ArrayList<>();

        repository.remove(entity);
        LOGGER.info("Deleted judiciary availability rule with id: {}", Encode.forJava(request.getRuleId()));

        if (!affectedCourtScheduleIds.isEmpty()) {
            LOGGER.info("Deactivating judiciary {} from {} court schedule(s) covered by the deleted rule",
                    Encode.forJava(judiciaryId), affectedCourtScheduleIds.size());
            courtScheduleJudiciaryRepository.deactivateJudiciaryFromCourtSchedules(
                    judiciaryId, affectedCourtScheduleIds, Instant.now());
        }
        return affectedCourtScheduleIds;
    }

    @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops")
    // Each judiciary in the loop needs its own independent unavailabilityDates set,
    // populated as an out-parameter by compileAvailableDays - it cannot be shared or
    // hoisted without mixing dates across judiciaries.
    public FindJudiciaryAvailabilityResponse findJudiciaryAvailability(final FindJudiciaryAvailabilityRequest request) {
        final LocalDate startDate = request.getStartDate();
        final LocalDate endDate = request.getEndDate();
        final String courtHouseId = request.getCourtHouseId();
        final String judiciaryId = request.getJudiciaryId();
        LOGGER.info("Finding judiciary availability for: startDate={}, endDate={}, courtHouseId={}, judiciaryId={}",
                startDate, endDate, Encode.forJava(courtHouseId), Encode.forJava(judiciaryId));

        // Find all rules that overlap with the query date range
        final List<JudiciaryAvailabilityRule> rules = repository.findRulesByDateRange(
                startDate,
                endDate,
                courtHouseId,
                judiciaryId
        );

        LOGGER.info("Found {} rules overlapping with date range", rules.size());

        // Group rules by judiciaryId
        final Map<String, List<JudiciaryAvailabilityRule>> rulesByJudiciary = rules.stream()
                .collect(Collectors.groupingBy(JudiciaryAvailabilityRule::getJudiciaryId));

        // Compile rules for each judiciary
        final List<String> availableJudiciaries = new ArrayList<>();
        for (final Map.Entry<String, List<JudiciaryAvailabilityRule>> entry : rulesByJudiciary.entrySet()) {
            final String eachJudiciaryId = entry.getKey();
            final List<JudiciaryAvailabilityRule> judiciaryRules = entry.getValue();

            final Set<LocalDate> unavailabilityDates = new HashSet<>();
            // Compile available days for this judiciary
            final Set<String> compiledAvailableDays = compileAvailableDays(judiciaryRules, startDate, endDate, unavailabilityDates);

            // Check if any date in the query range matches the compiled days
            if (hasMatchingDates(startDate, endDate, compiledAvailableDays, unavailabilityDates)) {
                availableJudiciaries.add(eachJudiciaryId);
            }
        }

        LOGGER.info("Found {} available judiciaries", availableJudiciaries.size());
        return new FindJudiciaryAvailabilityResponse().availableJudiciaries(availableJudiciaries);
    }

    /**
     * Whether a stored rule session type covers a required listing session. AD covers AM, PM, and AD.
     */
    public static boolean coversSessionType(final SessionType ruleSession, final SessionType requiredSession) {
        Objects.requireNonNull(requiredSession, "requiredSession");
        final SessionType effective = ruleSession != null ? ruleSession : SessionType.AD;
        if (effective == SessionType.AD) {
            return true;
        }
        return effective == requiredSession;
    }

    /**
     * From refdata search candidates, returns IDs that are available for every required slot.
     * A judiciary is available for a slot only when a rule at the court house covers it, so a
     * judiciary with no rules, or with no rule on one of the slot dates, is not returned.
     */
    public List<String> findAvailableJudiciaryIdsFromList(
            final List<String> candidateJudiciaryIds,
            final LocalDate rangeStart,
            final LocalDate rangeEnd,
            final String courtHouseId,
            final List<DateSessionType> requiredSlots,
            final boolean matchSessionType) {

        if (candidateJudiciaryIds == null || candidateJudiciaryIds.isEmpty()) {
            return List.of();
        }

        final List<JudiciaryAvailabilityRule> rules = repository.findRulesByDateRangeAndJudiciaryIds(
                rangeStart,
                rangeEnd,
                courtHouseId,
                candidateJudiciaryIds);

        final Map<String, List<JudiciaryAvailabilityRule>> byJudiciary = rules.stream()
                .collect(Collectors.groupingBy(JudiciaryAvailabilityRule::getJudiciaryId));

        final List<String> available = new ArrayList<>();
        for (final String judiciaryId : candidateJudiciaryIds) {
            final List<JudiciaryAvailabilityRule> availabilityRulesForJudiciary = byJudiciary.getOrDefault(judiciaryId, List.of());
            if (isAvailableForAllSchedules(availabilityRulesForJudiciary, requiredSlots, matchSessionType)) {
                available.add(judiciaryId);
            }
        }
        return available;
    }

    private boolean isAvailableForAllSchedules(
            final List<JudiciaryAvailabilityRule> rulesForOneJudiciary,
            final List<DateSessionType> requiredSlots,
            final boolean matchSessionType) {
        for (final DateSessionType slot : requiredSlots) {
            if (!judiciaryAvailableForSlot(rulesForOneJudiciary, slot, matchSessionType)) {
                return false;
            }
        }
        return true;
    }

    private boolean judiciaryAvailableForSlot(
            final List<JudiciaryAvailabilityRule> judiciaryRules,
            final DateSessionType slot,
            final boolean matchSessionType) {

        final LocalDate d = slot.date();
        final List<JudiciaryAvailabilityRule> rulesOnDate = judiciaryRules.stream()
                .filter(r -> !r.getFromDate().isAfter(d) && !r.getToDate().isBefore(d))
                .toList();

        if (rulesOnDate.isEmpty()) {
            return false;
        }

        final List<JudiciaryAvailabilityRule> applicable;
        if (matchSessionType && slot.sessionType() != null) {
            applicable = rulesOnDate.stream()
                    .filter(r -> coversSessionType(r.getSessionType(), slot.sessionType()))
                    .toList();
            if (applicable.isEmpty()) {
                return false;
            }
        } else {
            applicable = rulesOnDate;
        }

        final Set<LocalDate> unavailabilityDates = new HashSet<>();
        final Set<String> compiled = compileAvailableDays(applicable, d, d, unavailabilityDates);
        return hasMatchingDates(d, d, compiled, unavailabilityDates);
    }

    public FindJudiciaryAvailabilityRuleResponse findJudiciaryAvailabilityRules(final FindJudiciaryAvailabilityRuleRequest query) {
        final LocalDate startDate = query.getStartDate();
        final LocalDate endDate = query.getEndDate();
        final String courtHouseId = query.getCourtHouseId();
        final String judiciaryId = query.getJudiciaryId();

        LOGGER.info("Finding judiciary availability rules for: startDate={}, endDate={}, courtHouseId={}, judiciaryId={}",
                startDate, endDate, Encode.forJava(courtHouseId), Encode.forJava(judiciaryId));

        // Get default pagination values if not provided
        final int pageSize = query.getPageSize() != null ? query.getPageSize() : 20;
        final int pageNumber = query.getPageNumber() != null ? query.getPageNumber() : 1;
        final boolean withJudiciary = Boolean.TRUE.equals(query.getWithJudiciary());

        // Find rules with pagination
        final Map.Entry<Integer, List<JudiciaryAvailabilityRule>> result = repository.findRulesByDateRangeWithPagination(
                startDate,
                endDate,
                courtHouseId,
                judiciaryId,
                pageSize,
                pageNumber
        );

        final int totalCount = result.getKey();
        final List<JudiciaryAvailabilityRule> rules = result.getValue();

        LOGGER.info("Found {} rules (total: {}) for page {} with page size {}", rules.size(), totalCount, pageNumber, pageSize);

        // Convert entities to response objects
        final List<JudiciaryAvailabilityRuleResponse> ruleResponses = rules.stream()
                .map(this::convertToResponse)
                .toList();

        final FindJudiciaryAvailabilityRuleResponse response = new FindJudiciaryAvailabilityRuleResponse()
                .rules(ruleResponses).totalCount(totalCount).pageNumber(pageNumber).pageSize(pageSize);

        // Always initialize judiciaries list (empty if not requested)
        final List<Judiciary> judiciaries = new ArrayList<>();

        // Fetch judiciaries if requested
        if (withJudiciary) {
            final List<String> judiciaryIdList = extractUniqueJudiciaryIds(rules);
            if (!judiciaryIdList.isEmpty()) {
                final List<Judiciary> fetchedJudiciaries = referenceDataService.getJudiciariesWithSpecialismByIds(judiciaryIdList);
                judiciaries.addAll(fetchedJudiciaries);
                LOGGER.info("Fetched {} judiciaries for {} unique IDs", fetchedJudiciaries.size(), judiciaryIdList.size());
            }
        }

        response.setJudiciaries(judiciaries);

        return response;
    }

    public GetJudiciaryAvailabilityRuleResponse getJudiciaryAvailabilityRule(final GetJudiciaryAvailabilityRuleRequest request) {
        final String ruleId = request.getRuleId();
        final Boolean withJudiciaryParam = request.getWithJudiciary();
        LOGGER.info("Getting judiciary availability rule for ruleId: {}", Encode.forJava(ruleId));

        if (ruleId == null || ruleId.isEmpty()) {
            throw new IllegalArgumentException("Rule ID is required");
        }

        final JudiciaryAvailabilityRule entity = repository.findById(ruleId).orElse(null);
        if (entity == null) {
            LOGGER.warn(JUDICIARY_AVAILABILITY_RULE_WITH_ID_NOT_FOUND, Encode.forJava(ruleId));
            throw new IllegalArgumentException(RULE_NOT_FOUND);
        }

        final JudiciaryAvailabilityRuleResponse ruleResponse = convertToResponse(entity);

        // Fetch judiciary if requested
        final boolean withJudiciary = Boolean.TRUE.equals(withJudiciaryParam);
        Judiciary judiciary = null;
        if (withJudiciary && entity.getJudiciaryId() != null) {
            final List<String> judiciaryIdList = List.of(entity.getJudiciaryId());
            final List<Judiciary> fetchedJudiciaries = referenceDataService.getJudiciariesWithSpecialismByIds(judiciaryIdList);
            if (!fetchedJudiciaries.isEmpty()) {
                judiciary = fetchedJudiciaries.get(0);
                LOGGER.info("Fetched judiciary for ruleId {}", Encode.forJava(ruleId));
            }
        }

        return new GetJudiciaryAvailabilityRuleResponse().rule(ruleResponse).judiciary(judiciary);
    }


    private JudiciaryAvailabilityRuleResponse convertToResponse(final JudiciaryAvailabilityRule entity) {
        final JudiciaryAvailabilityRuleResponse response = new JudiciaryAvailabilityRuleResponse();
        response.setId(entity.getId());
        response.setJudiciaryId(entity.getJudiciaryId());
        response.setCourtHouseId(entity.getCourtHouseId());
        response.setStartDate(entity.getFromDate());
        response.setEndDate(entity.getToDate());
        response.setSessionType(entity.getSessionType() == null ? null : entity.getSessionType().name());

        // Convert entity repeat days (enum) to wire repeat days (String)
        if (entity.getRepeatDays() != null && !entity.getRepeatDays().isEmpty()) {
            final List<String> repeatDays = new ArrayList<>();
            for (final uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryAvailabilityRuleRepeatDay entityDay : entity.getRepeatDays()) {
                repeatDays.add(entityDay.getDayOfWeek().getWireValue());
            }
            response.setRepeatDays(repeatDays);
        }

        // Convert entity unavailabilities to wire unavailabilities
        if (entity.getUnavailabilities() != null && !entity.getUnavailabilities().isEmpty()) {
            final List<JudiciaryUnavailability> unavailabilities = new ArrayList<>();
            for (final uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability entityUnavailability : entity.getUnavailabilities()) {
                unavailabilities.add(new JudiciaryUnavailability()
                        .startDate(entityUnavailability.getFromDate())
                        .endDate(entityUnavailability.getToDate())
                        .reason(entityUnavailability.getReason() == null ? null : entityUnavailability.getReason().name()));
            }
            response.setUnavailabilities(unavailabilities);
        }

        return response;
    }

    /**
     * Compile available days by:
     * 1. Starting with an empty set
     * 2. Adding days from "Available" rules
     * 3. Removing days from "Unavailable" rules
     * 4. Eliminating duplications
     */
    private Set<String> compileAvailableDays(
            final List<JudiciaryAvailabilityRule> rules,
            final LocalDate queryStartDate,
            final LocalDate queryEndDate, final Set<LocalDate> unavailabilityDays) {

        final Set<String> availableDays = new HashSet<>();

        for (final JudiciaryAvailabilityRule rule : rules) {
            // Always add days from the rule (rule defines availability)
            final Set<String> ruleDays = extractDaysFromRule(rule, queryStartDate, queryEndDate);
            availableDays.addAll(ruleDays);

            // Remove days that are marked as unavailable
            if (rule.getUnavailabilities() != null && !rule.getUnavailabilities().isEmpty()) {
                final Set<LocalDate> unavailableDays = extractDaysFromUnavailabilities(
                        rule.getUnavailabilities(), queryStartDate, queryEndDate);
                unavailabilityDays.addAll(unavailableDays);
            }
        }

        return availableDays;
    }

    /**
     * Extract days from a rule, considering recurring patterns and indices.
     */
    private Set<String> extractDaysFromRule(
            final JudiciaryAvailabilityRule rule,
            final LocalDate queryStartDate,
            final LocalDate queryEndDate) {

        final Set<String> days = new HashSet<>();

        if (rule.getRepeatDays() == null || rule.getRepeatDays().isEmpty()) {
            return days;
        }

        // Determine the effective date range (intersection of rule dates and query dates)
        final LocalDate effectiveStart = rule.getFromDate().isAfter(queryStartDate) ? rule.getFromDate() : queryStartDate;
        final LocalDate effectiveEnd = rule.getToDate().isBefore(queryEndDate) ? rule.getToDate() : queryEndDate;

        for (final uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryAvailabilityRuleRepeatDay repeatDay : rule.getRepeatDays()) {
            final AvailabilityDayOfWeek dayName = repeatDay.getDayOfWeek();
            // Add all matching days in the date range (recurringType removed, always weekly behavior)
            addDaysForDateRange(days, dayName, effectiveStart, effectiveEnd);
        }

        return days;
    }

    /**
     * Extract days from unavailabilities (all days within each unavailability date range).
     */
    private Set<LocalDate> extractDaysFromUnavailabilities(
            final List<uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability> unavailabilities,
            final LocalDate queryStartDate,
            final LocalDate queryEndDate) {

        final Set<LocalDate> days = new HashSet<>();

        for (final uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability unavailability : unavailabilities) {
            // Determine the effective date range (intersection of unavailability dates and query dates)
            final LocalDate effectiveStart = unavailability.getFromDate().isAfter(queryStartDate) 
                    ? unavailability.getFromDate() 
                    : queryStartDate;
            final LocalDate effectiveEnd = unavailability.getToDate().isBefore(queryEndDate) 
                    ? unavailability.getToDate() 
                    : queryEndDate;

            // If there's no overlap, skip this unavailability
            if (effectiveStart.isAfter(effectiveEnd)) {
                continue;
            }

            // Add all days within the unavailability date range
            LocalDate current = effectiveStart;
            while (!current.isAfter(effectiveEnd)) {
                days.add(current);
                current = current.plusDays(1);
            }
        }

        return days;
    }

    /**
     * Add all occurrences of a day of week within the date range.
     */
    private void addDaysForDateRange(final Set<String> days, final AvailabilityDayOfWeek dayName, final LocalDate start, final LocalDate end) {
        final DayOfWeek targetDayOfWeek = convertDayNameToDayOfWeek(dayName);
        if (targetDayOfWeek == null) {
            return;
        }

        LocalDate current = start;
        while (!current.isAfter(end)) {
            if (current.getDayOfWeek() == targetDayOfWeek) {
                days.add(targetDayOfWeek.getDisplayName(TextStyle.FULL, Locale.UK));
            }
            current = current.plusDays(1);
        }
    }


    /**
     * Convert day name (e.g., "Monday") to DayOfWeek enum.
     */
    private DayOfWeek convertDayNameToDayOfWeek(final AvailabilityDayOfWeek dayName) {
        if (dayName == null) {
            return null;
        }
        try {
            // Convert title case enum name (e.g., "Monday") to uppercase for java.time.DayOfWeek (e.g., "MONDAY")
            return DayOfWeek.valueOf(dayName.name().toUpperCase(Locale.UK));
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Invalid day name: {}", dayName);
            return null;
        }
    }

    /**
     * Check if any date in the query range has a day of week that matches the compiled available days.
     */
    private boolean hasMatchingDates(final LocalDate start, final LocalDate end, final Set<String> availableDays, final Set<LocalDate> unavailabilityDates) {
        if (availableDays.isEmpty()) {
            return false;
        }

        LocalDate current = start;
        while (!current.isAfter(end)) {
            if (unavailabilityDates.contains(current)) {
                current = current.plusDays(1);
                continue;
            }
            
            final DayOfWeek dayOfWeek = current.getDayOfWeek();
            final String dayName = dayOfWeek.getDisplayName(TextStyle.FULL, Locale.UK);
            if (availableDays.contains(dayName)) {
                return true;
            }
            current = current.plusDays(1);
        }

        return false;
    }

    /**
     * Populates entity fields from request (judiciaryId, courtHouseId, startDate, endDate, sessionType).
     * These fields are required as per contract. {@code AddJudiciaryAvailabilityRuleRequest}
     * and {@code UpdateJudiciaryAvailabilityRuleRequest} share these five fields but no
     * common Java supertype (openapi-generator flattens {@code allOf} into a standalone class
     * rather than inheritance), so callers assemble the shared
     * {@code JudiciaryAvailabilityRuleDetails} from their own request before calling
     * this method.
     */
    private void populateEntityFields(final JudiciaryAvailabilityRule entity,
                                     final JudiciaryAvailabilityRuleDetails details) {
        entity.setJudiciaryId(details.getJudiciaryId());
        entity.setCourtHouseId(details.getCourtHouseId());
        entity.setFromDate(details.getStartDate());
        entity.setToDate(details.getEndDate());
        entity.setSessionType(details.getSessionType() != null ? SessionType.valueOf(details.getSessionType()) : SessionType.AD);
    }

    private JudiciaryAvailabilityRuleDetails toDetails(final AddJudiciaryAvailabilityRuleRequest request) {
        return new JudiciaryAvailabilityRuleDetails()
                .judiciaryId(request.getJudiciaryId())
                .courtHouseId(request.getCourtHouseId())
                .startDate(request.getStartDate())
                .endDate(request.getEndDate())
                .sessionType(request.getSessionType());
    }

    private JudiciaryAvailabilityRuleDetails toDetails(final UpdateJudiciaryAvailabilityRuleRequest request) {
        return new JudiciaryAvailabilityRuleDetails()
                .judiciaryId(request.getJudiciaryId())
                .courtHouseId(request.getCourtHouseId())
                .startDate(request.getStartDate())
                .endDate(request.getEndDate())
                .sessionType(request.getSessionType());
    }

    /**
     * Converts wire repeat days (String) to entity repeat days.
     * repeatDays is required as per contract. Day names are matched case-insensitively
     * ("monday" -> "Monday") and unrecognised values are skipped with a warning, as the
     * former hand-written request converter did.
     */
    private List<uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryAvailabilityRuleRepeatDay> convertRepeatDaysToEntity(
            final List<String> wireRepeatDays) {
        if (wireRepeatDays == null) {
            return new ArrayList<>();
        }
        return wireRepeatDays.stream()
                .map(JudiciaryAvailabilityService::toAvailabilityDayOfWeek)
                .flatMap(Optional::stream)
                .map(uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryAvailabilityRuleRepeatDay::new)
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private static Optional<AvailabilityDayOfWeek> toAvailabilityDayOfWeek(final String dayOfWeek) {
        if (dayOfWeek == null || dayOfWeek.isEmpty()) {
            return Optional.empty();
        }
        final String titleCase = dayOfWeek.substring(0, 1).toUpperCase(Locale.ROOT) + dayOfWeek.substring(1).toLowerCase(Locale.ROOT);
        try {
            return Optional.of(AvailabilityDayOfWeek.fromWireValue(titleCase));
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Ignoring unrecognised repeatDays value '{}': {}", Encode.forJava(dayOfWeek), e.getMessage());
            return Optional.empty();
        }
    }

    // A distinct entity is required per new unavailability period — cannot be shared or hoisted.
    private uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability newUnavailabilityEntity(
            final JudiciaryUnavailability wireEntry,
            final JudiciaryAvailabilityRule rule) {
        final uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability entry =
                new uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability();
        entry.setId(randomUUID().toString());
        entry.setRule(rule);
        entry.setFromDate(wireEntry.getStartDate());
        entry.setToDate(wireEntry.getEndDate());
        entry.setReason(wireEntry.getReason() == null ? null : UnavailabilityReason.valueOf(wireEntry.getReason()));
        return entry;
    }

    /**
     * Converts wire unavailabilities to entity unavailabilities.
     */
    @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops")
    // A distinct entity is required per domain unavailability request, one per list element.
    private List<uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability> convertUnavailabilitiesToEntity(
            final List<JudiciaryUnavailability> wireUnavailabilities,
            final JudiciaryAvailabilityRule entity) {
        final List<uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability> entityUnavailabilities = new ArrayList<>();
        if (wireUnavailabilities != null && !wireUnavailabilities.isEmpty()) {
            for (final JudiciaryUnavailability unavailabilityRequest : wireUnavailabilities) {
                final uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability unavailability =
                        new uk.gov.moj.cpp.courtscheduler.persist.entity.JudiciaryUnavailability();
                unavailability.setId(randomUUID().toString());
                unavailability.setRule(entity);
                unavailability.setFromDate(unavailabilityRequest.getStartDate());
                unavailability.setToDate(unavailabilityRequest.getEndDate());
                unavailability.setReason(unavailabilityRequest.getReason() == null ? null : UnavailabilityReason.valueOf(unavailabilityRequest.getReason()));

                entityUnavailabilities.add(unavailability);
                LOGGER.debug("Created judiciary unavailability with id: {}", unavailability.getId());
            }
        }
        return entityUnavailabilities;
    }

    /**
     * Extracts unique judiciary IDs from rules.
     */
    private List<String> extractUniqueJudiciaryIds(final List<JudiciaryAvailabilityRule> rules) {
        final Set<String> judiciaryIds = rules.stream()
                .map(JudiciaryAvailabilityRule::getJudiciaryId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return new ArrayList<>(judiciaryIds);
    }

    /**
     * Validates an add judiciary availability rule request.
     * Returns the first validation error message encountered, or null if validation passed.
     */
    public String validateAddJudiciaryAvailabilityRule(final AddJudiciaryAvailabilityRuleRequest request) {
        String error = validateDateRangeMaxThreeYears(request.getStartDate(), request.getEndDate());
        if (error != null) {
            return error;
        }

        error = validateFutureDatesForCreation(request);
        if (error != null) {
            return error;
        }

        error = validateUnavailabilityDateRanges(request.getStartDate(), request.getEndDate(), request.getUnavailabilities());
        if (error != null) {
            return error;
        }

        error = validateUnavailabilityOverlaps(request.getUnavailabilities());
        if (error != null) {
            return error;
        }

        error = validateOverlappingRules(request.getJudiciaryId(), request.getStartDate(), request.getEndDate(), null);
        if (error != null) {
            return error;
        }

        error = validateUnavailabilityAffectsAssignedSessions(request.getJudiciaryId(), request.getUnavailabilities());

        return error;
    }

    private String validateDateRangeMaxThreeYears(final LocalDate startDate, final LocalDate endDate) {
        if (startDate != null && endDate != null) {
            final long yearsBetween = java.time.temporal.ChronoUnit.YEARS.between(startDate, endDate);
            if (yearsBetween > MAX_DATE_RANGE_YEARS) {
                return DATE_RANGE_MUST_BE_3_YEARS_OR_LESS;
            }
        }
        return null;
    }

    private String validateFutureDatesForCreation(final AddJudiciaryAvailabilityRuleRequest request) {
        final LocalDate today = LocalDate.now();
        if (request.getStartDate() != null && request.getStartDate().isBefore(today)) {
            return START_DATE_MUST_BE_IN_FUTURE;
        }
        if (request.getEndDate() != null && request.getEndDate().isBefore(today)) {
            return END_DATE_MUST_BE_IN_FUTURE;
        }
        return null;
    }

    private String validateUnavailabilityDateRanges(final LocalDate startDate, final LocalDate endDate,
                                                     final List<JudiciaryUnavailability> unavailabilities) {
        if (unavailabilities == null || unavailabilities.isEmpty()) {
            return null;
        }

        for (int i = 0; i < unavailabilities.size(); i++) {
            final JudiciaryUnavailability unavailability = unavailabilities.get(i);
            if (unavailability.getStartDate() != null && unavailability.getEndDate() != null) {
                if (startDate != null && unavailability.getStartDate().isBefore(startDate)) {
                    return String.format(UNAVAILABILITY_START_DATE_MUST_BE_BETWEEN, i + 1, startDate, endDate);
                }
                if (endDate != null && unavailability.getEndDate().isAfter(endDate)) {
                    return String.format(UNAVAILABILITY_END_DATE_MUST_BE_BETWEEN, i + 1, startDate, endDate);
                }
            }
        }
        return null;
    }

    private String validateUnavailabilityOverlaps(final List<JudiciaryUnavailability> unavailabilities) {
        if (unavailabilities == null || unavailabilities.isEmpty()) {
            return null;
        }

        for (int i = 0; i < unavailabilities.size(); i++) {
            for (int j = i + 1; j < unavailabilities.size(); j++) {
                final JudiciaryUnavailability u1 = unavailabilities.get(i);
                final JudiciaryUnavailability u2 = unavailabilities.get(j);
                if (doDateRangesOverlap(u1.getStartDate(), u1.getEndDate(), u2.getStartDate(), u2.getEndDate())) {
                    return UNAVAILABILITY_DATES_CANNOT_OVERLAP;
                }
            }
        }
        return null;
    }

    private String validateOverlappingRules(final String judiciaryId, final LocalDate startDate, final LocalDate endDate, final String excludeRuleId) {
        if (judiciaryId == null || startDate == null || endDate == null) {
            return null;
        }

        final List<JudiciaryAvailabilityRule> overlappingRules = repository.findRulesByDateRange(
                startDate,
                endDate,
                null, // courtHouseId - check all court houses
                judiciaryId
        );

        final List<JudiciaryAvailabilityRule> rulesToCheck = excludeRuleId != null
                ? overlappingRules.stream()
                        .filter(rule -> !rule.getId().equals(excludeRuleId))
                        .toList()
                : overlappingRules;

        if (!rulesToCheck.isEmpty()) {
            return JUDICIARY_ALREADY_ASSIGNED_DURING_DATES;
        }

        return null;
    }

    private String validateUnavailabilityAffectsAssignedSessions(final String judiciaryId, final List<JudiciaryUnavailability> unavailabilities) {
        if (judiciaryId == null) {
            return null;
        }

        if (unavailabilities == null || unavailabilities.isEmpty()) {
            return null;
        }

        for (final JudiciaryUnavailability unavailability : unavailabilities) {
            if (unavailability.getStartDate() != null && unavailability.getEndDate() != null) {
                final List<String> affectedSessions = courtScheduleJudiciaryRepository
                        .findCourtScheduleIdsByJudiciaryAndDateRange(
                                judiciaryId,
                                unavailability.getStartDate(),
                                unavailability.getEndDate()
                        );
                if (!affectedSessions.isEmpty()) {
                    return String.format(ADDING_UNAVAILABILITY_WOULD_AFFECT_SESSIONS,
                            unavailability.getStartDate(), unavailability.getEndDate(), affectedSessions.size());
                }
            }
        }
        return null;
    }

    /**
     * Validates an update judiciary availability rule request.
     * Returns the first validation error message encountered, or null if validation passed.
     */
    public String validateUpdateJudiciaryAvailabilityRule(final UpdateJudiciaryAvailabilityRuleRequest request) {
        String error = validateRuleIdForUpdate(request);
        if (error != null) {
            return error;
        }

        final JudiciaryAvailabilityRule existingRule = repository.findById(request.getRuleId()).orElse(null);
        error = validateExistingRule(existingRule);
        if (error != null) {
            return error;
        }

        error = validateDateRangeMaxThreeYears(request.getStartDate(), request.getEndDate());
        if (error != null) {
            return error;
        }

        error = validateChangedDatesForUpdate(request, existingRule);
        if (error != null) {
            return error;
        }

        error = validateDateRangeChangesAffectAssignedSessions(request, existingRule);
        if (error != null) {
            return error;
        }

        error = validateUnavailabilityDateRanges(request.getStartDate(), request.getEndDate(), request.getUnavailabilities());
        if (error != null) {
            return error;
        }

        error = validateUnavailabilityOverlaps(request.getUnavailabilities());
        if (error != null) {
            return error;
        }

        error = validateOverlappingRules(request.getJudiciaryId(), request.getStartDate(), request.getEndDate(), request.getRuleId());
        if (error != null) {
            return error;
        }

        error = validateUnavailabilityAffectsAssignedSessions(request.getJudiciaryId(), request.getUnavailabilities());

        return error;
    }

    private String validateRuleIdForUpdate(final UpdateJudiciaryAvailabilityRuleRequest request) {
        if (request.getRuleId() == null || request.getRuleId().isEmpty()) {
            return RULE_ID_REQUIRED_FOR_UPDATE;
        }
        return null;
    }

    private String validateExistingRule(final JudiciaryAvailabilityRule existingRule) {
        if (existingRule == null) {
            return String.format(RULE_NOT_FOUND);
        }
        return null;
    }

    private String validateChangedDatesForUpdate(final UpdateJudiciaryAvailabilityRuleRequest request,
                                               final JudiciaryAvailabilityRule existingRule) {
        if (existingRule == null) {
            return String.format(RULE_NOT_FOUND);
        }
        final LocalDate today = LocalDate.now();
        final boolean startDateChanged = !Objects.equals(existingRule.getFromDate(), request.getStartDate());
        final boolean endDateChanged = !Objects.equals(existingRule.getToDate(), request.getEndDate());

        if (startDateChanged && request.getStartDate() != null && request.getStartDate().isBefore(today)) {
            return NEW_START_DATE_MUST_BE_IN_FUTURE;
        }
        if (endDateChanged && request.getEndDate() != null && request.getEndDate().isBefore(today)) {
            return NEW_END_DATE_MUST_BE_IN_FUTURE;
        }
        return null;
    }

    private String validateDateRangeChangesAffectAssignedSessions(final UpdateJudiciaryAvailabilityRuleRequest request,
                                                                 final JudiciaryAvailabilityRule existingRule) {
        if (request.getJudiciaryId() == null) {
            return null;
        }

        final boolean startDateChanged = !Objects.equals(existingRule.getFromDate(), request.getStartDate());
        final boolean endDateChanged = !Objects.equals(existingRule.getToDate(), request.getEndDate());

        if (!startDateChanged && !endDateChanged) {
            return null;
        }

        final LocalDate oldStart = existingRule.getFromDate();
        final LocalDate oldEnd = existingRule.getToDate();
        final LocalDate newStart = request.getStartDate();
        final LocalDate newEnd = request.getEndDate();

        if (startDateChanged && newStart != null && newStart.isAfter(oldStart)) {
            final String error = validateStartDateChangeAffectsSessions(request.getJudiciaryId(), oldStart, newStart);
            if (error != null) {
                return error;
            }
        }

        if (endDateChanged && newEnd != null && newEnd.isBefore(oldEnd)) {
            final String error = validateEndDateChangeAffectsSessions(request.getJudiciaryId(), oldEnd, newEnd);
            if (error != null) {
                return error;
            }
        }
        return null;
    }

    private String validateStartDateChangeAffectsSessions(final String judiciaryId,
                                                        final LocalDate oldStart,
                                                        final LocalDate newStart) {
        final List<String> affectedSessions = courtScheduleJudiciaryRepository
                .findCourtScheduleIdsByJudiciaryAndDateRange(
                        judiciaryId,
                        oldStart,
                        newStart.minusDays(1)
                );
        if (!affectedSessions.isEmpty()) {
            return "Changing the start date affects " + affectedSessions.size() +
                    " sessions already assigned between " + oldStart + " and " + newStart +
                    ". Review these sessions before you continue.";
        }
        return null;
    }

    private String validateEndDateChangeAffectsSessions(final String judiciaryId,
                                                      final LocalDate oldEnd,
                                                      final LocalDate newEnd) {
        final List<String> affectedSessions = courtScheduleJudiciaryRepository
                .findCourtScheduleIdsByJudiciaryAndDateRange(
                        judiciaryId,
                        newEnd.plusDays(1),
                        oldEnd
                );
        if (!affectedSessions.isEmpty()) {
            return String.format(CHANGING_END_DATE_FROM_TO_WOULD_AFFECT, oldEnd, newEnd, affectedSessions.size());
        }
        return null;
    }


    /**
     * Checks if two date ranges overlap.
     */
    private boolean doDateRangesOverlap(final LocalDate start1, final LocalDate end1, 
                                       final LocalDate start2, final LocalDate end2) {
        if (start1 == null || end1 == null || start2 == null || end2 == null) {
            return false;
        }
        // Two ranges overlap if: start1 <= end2 AND start2 <= end1
        return !start1.isAfter(end2) && !start2.isAfter(end1);
    }

    /**
     * Validates if a judiciary availability rule can be deleted.
     * Checks if the rule is already applied/assigned to a session.
     * Returns an error message if the rule is applied to sessions, null otherwise.
     */
    public String validateDeleteJudiciaryAvailabilityRule(final DeleteJudiciaryAvailabilityRuleRequest request) {
        LOGGER.info("Validating delete for judiciary availability rule: {}", Encode.forJava(String.valueOf(request)));

        if (request == null || request.getRuleId() == null || request.getRuleId().isEmpty()) {
            return RULE_ID_REQUIRED;
        }

        final JudiciaryAvailabilityRule rule = repository.findById(request.getRuleId()).orElse(null);
        if (rule == null) {
            LOGGER.warn(JUDICIARY_AVAILABILITY_RULE_WITH_ID_NOT_FOUND, Encode.forJava(request.getRuleId()));
            return String.format(RULE_NOT_FOUND);
        }

        // Find court schedules (sessions) that match the rule's criteria
        final String sessionType = rule.getSessionType() != null ? rule.getSessionType().name() : "AD";
        final List<Object[]> matchingSessions = courtScheduleJudiciaryRepository
                .findCourtScheduleIdsByJudiciaryDateRangeAndSessionType(
                        rule.getJudiciaryId(),
                        rule.getFromDate(),
                        rule.getToDate(),
                        sessionType
                );

        if (matchingSessions.isEmpty()) {
            LOGGER.info("No matching sessions found for rule {}", Encode.forJava(request.getRuleId()));
            return null;
        } else {
            return CANNOT_DELETE_ITINERARY_IN_USE;
        }
    }
}

