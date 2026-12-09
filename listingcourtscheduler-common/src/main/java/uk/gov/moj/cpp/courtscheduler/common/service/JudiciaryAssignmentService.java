package uk.gov.moj.cpp.courtscheduler.common.service;

import static java.util.Collections.emptyList;
import static java.util.Objects.isNull;
import static org.apache.commons.collections.CollectionUtils.isEmpty;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static uk.gov.moj.cpp.courtscheduler.persist.entity.RotaProcessLog.RotaProcessLogBuilder.rotaProcessLog;

import uk.gov.moj.cpp.courtscheduler.common.exception.MissingDataError;
import uk.gov.moj.cpp.courtscheduler.common.service.mapper.CourtScheduleJudiciaryMapper;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AssignJudiciariesResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AssignmentFailure;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtScheduleJudiciary;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Judiciary;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AssignJudiciariesRequest;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AssignJudiciaryToSessionsRequest;
import uk.gov.moj.cpp.courtscheduler.openapi.model.JudiciaryAssignment;
import uk.gov.moj.cpp.courtscheduler.openapi.model.SessionJudiciary;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule;
import uk.gov.moj.cpp.courtscheduler.persist.entity.RotaProcessLog;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleJudiciaryRepository;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.transaction.annotation.Transactional;

import org.owasp.encoder.Encode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;

@Service
public class JudiciaryAssignmentService {

    private static final Logger LOGGER = LoggerFactory.getLogger(JudiciaryAssignmentService.class);

    private static final int MAX_JUDICIARY_PER_BENCH = 4;
    private static final int MAX_MAGISTRATES = 2;
    private static final int MAX_JUDGE_OR_RECORDER = 1;

    @Inject
    private CourtScheduleRepository courtScheduleRepository;

    @Inject
    private CourtScheduleJudiciaryRepository courtScheduleJudiciaryRepository;

    @Inject
    private ReferenceDataMapperService referenceDataMapperService;

    @Inject
    private RotaProcessLogService rotaProcessLogService;

    @Inject
    private JudiciaryChangeDetectionService judiciaryChangeDetectionService;

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<String> assignJudiciaries(final AssignJudiciariesRequest request, final String executionId) {
        final List<JudiciaryAssignment> assignments = Optional.ofNullable(request)
                .map(AssignJudiciariesRequest::getJudiciaries)
                .orElse(emptyList());

        if (isEmpty(assignments)) {
            return List.of();
        }

        final List<String> allCourtScheduleIds = assignments.stream()
                .filter(Objects::nonNull)
                .flatMap(assignment -> sanitizeSessionIds(assignment.getSessionIds()).stream())
                .distinct()
                .collect(Collectors.toList());

        final Map<String, List<Integer>> preHashMap =
                judiciaryChangeDetectionService.buildCourtScheduleJudiciaryHashMap(allCourtScheduleIds);
        LOGGER.info("Pre-assignment: captured judiciary hash map for {} court schedule(s), executionId={}",
                preHashMap.size(), executionId);

        assignJudiciaries(request, executionId, false);

        final Map<String, List<Integer>> postHashMap =
                judiciaryChangeDetectionService.buildCourtScheduleJudiciaryHashMap(allCourtScheduleIds);
        LOGGER.info("Post-assignment: captured judiciary hash map for {} court schedule(s), executionId={}",
                postHashMap.size(), executionId);

        final List<String> changedCourtScheduleIds =
                judiciaryChangeDetectionService.findChangedCourtScheduleIds(preHashMap, postHashMap);
        LOGGER.info("Found {} changed court schedule IDs after assignment, executionId={}",
                changedCourtScheduleIds.size(), executionId);

        return changedCourtScheduleIds;
    }

    /**
     * User-facing replace-all: clears all judiciary rows for the given court schedules, then assigns
     * the Cartesian product of {@code judiciary} × {@code courtScheduleIds}. Validates same courthouse
     * and bench composition (max 4, max 2 magistrates, max 1 judge/recorder).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<String> assignJudiciaryToSessions(final AssignJudiciaryToSessionsRequest request,
                                                  final String executionId) {
        if (request == null || request.getCourtScheduleIds() == null || request.getCourtScheduleIds().isEmpty()) {
            throw new IllegalArgumentException("courtScheduleIds must contain at least one court schedule id.");
        }
        final List<String> courtScheduleIds = request.getCourtScheduleIds().stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .collect(Collectors.toCollection(ArrayList::new));
        if (courtScheduleIds.isEmpty()) {
            throw new IllegalArgumentException("courtScheduleIds must contain at least one court schedule id.");
        }

        final List<SessionJudiciary> sessionJudiciaries =
                Optional.ofNullable(request.getJudiciary()).orElse(emptyList());
        validateSessionJudiciaries(sessionJudiciaries);
        validateBenchComposition(sessionJudiciaries);

        final List<CourtSchedule> schedules =
                courtScheduleRepository.findByCourtScheduleIds(new ArrayList<>(courtScheduleIds));
        final Map<String, CourtSchedule> scheduleById = schedules.stream()
                .collect(Collectors.toMap(CourtSchedule::getCourtScheduleId, Function.identity(), (a, b) -> a));

        if (scheduleById.size() != courtScheduleIds.size()) {
            throw new IllegalArgumentException("One or more court schedule ids were not found.");
        }

        final List<CourtSchedule> orderedSchedules = courtScheduleIds.stream()
                .map(scheduleById::get)
                .collect(Collectors.toList());
        validateSameCourthouse(orderedSchedules);

        final Map<String, List<Integer>> preHashMap =
                judiciaryChangeDetectionService.buildCourtScheduleJudiciaryHashMap(courtScheduleIds);
        LOGGER.info("Pre-assignJudiciaryToSessions: captured judiciary hash map for {} court schedule(s), executionId={}",
                preHashMap.size(), executionId);

        courtScheduleJudiciaryRepository.deleteAllAssignmentsForCourtScheduleIds(courtScheduleIds);

        final Instant now = Instant.now();
        int persisted = 0;
        for (final String sessionId : courtScheduleIds) {
            final CourtSchedule schedule = scheduleById.get(sessionId);
            for (final SessionJudiciary sessionJudiciary : sessionJudiciaries) {
                final String judicialId = sessionJudiciary.getJudicialId().trim();
                final Judiciary ref = referenceDataMapperService.findById(judicialId)
                        .orElseThrow(() -> judiciaryNotFoundException(judicialId));
                final CourtScheduleJudiciary domain =
                        buildCourtScheduleJudiciaryForSessionsUi(ref, schedule, sessionId, now, sessionJudiciary);
                persistEntityWithEntityManager(CourtScheduleJudiciaryMapper.toEntity(domain));
                persisted++;
            }
        }
        if (persisted > 0) {
            entityManager.flush();
        }
        LOGGER.info("assignJudiciaryToSessions: courtSchedules={}, sessionJudiciaries={}, persisted={}, executionId={}",
                courtScheduleIds.size(), sessionJudiciaries.size(), persisted, executionId);

        final Map<String, List<Integer>> postHashMap =
                judiciaryChangeDetectionService.buildCourtScheduleJudiciaryHashMap(courtScheduleIds);
        LOGGER.info("Post-assignJudiciaryToSessions: captured judiciary hash map for {} court schedule(s), executionId={}",
                postHashMap.size(), executionId);

        return judiciaryChangeDetectionService.findChangedCourtScheduleIds(preHashMap, postHashMap);
    }

    private static String extractJudiciaryType(final SessionJudiciary sessionJudiciary) {
        return sessionJudiciary.getJudicialRoleType() == null ? null : sessionJudiciary.getJudicialRoleType().getJudiciaryType();
    }

    private IllegalArgumentException judiciaryNotFoundException(final String judicialId) {
        return new IllegalArgumentException("Judiciary not found: " + judicialId);
    }

    private void validateSessionJudiciaries(final List<SessionJudiciary> sessionJudiciaries) {
        final Set<String> seen = new HashSet<>();
        for (final SessionJudiciary sessionJudiciary : sessionJudiciaries) {
            if (sessionJudiciary == null || isBlank(sessionJudiciary.getJudicialId())) {
                throw new IllegalArgumentException("Each judiciary entry must include a judicialId.");
            }
            if (isBlank(extractJudiciaryType(sessionJudiciary))) {
                throw new IllegalArgumentException("Each judiciary entry must include judicialRoleType.judiciaryType.");
            }
            final String id = sessionJudiciary.getJudicialId().trim();
            if (!seen.add(id)) {
                throw new IllegalArgumentException("Duplicate judicialId in request: " + id);
            }
        }
    }

    private void validateBenchComposition(final List<SessionJudiciary> sessionJudiciaries) {
        if (sessionJudiciaries.size() > MAX_JUDICIARY_PER_BENCH) {
            throw new IllegalArgumentException("A maximum of " + MAX_JUDICIARY_PER_BENCH + " judiciary members is allowed.");
        }
        int magistrates = 0;
        int judgesOrRecorders = 0;
        for (final SessionJudiciary sessionJudiciary : sessionJudiciaries) {
            if (sessionJudiciary == null) {
                continue;
            }
            final String raw = extractJudiciaryType(sessionJudiciary);
            if (isBlank(raw)) {
                continue;
            }
            final String t = raw.trim().toUpperCase(Locale.UK);
            if (t.contains("MAGISTRATE")) {
                magistrates++;
            } else if (t.contains("RECORDER") || (t.contains("JUDGE") && !t.contains("MAGISTRATE"))) {
                judgesOrRecorders++;
            }
        }
        if (magistrates > MAX_MAGISTRATES) {
            throw new IllegalArgumentException("A maximum of " + MAX_MAGISTRATES + " magistrates is allowed.");
        }
        if (judgesOrRecorders > MAX_JUDGE_OR_RECORDER) {
            throw new IllegalArgumentException("A maximum of one judge or recorder is allowed.");
        }
    }

    private void validateSameCourthouse(final List<CourtSchedule> schedules) {
        String house = null;
        for (final CourtSchedule schedule : schedules) {
            if (schedule == null) {
                continue;
            }
            final String hid = schedule.getCourtHouseId();
            if (house == null) {
                house = hid;
            } else if (!Objects.equals(house, hid)) {
                throw new IllegalArgumentException("All court schedules must belong to the same courthouse.");
            }
        }
    }

    private CourtScheduleJudiciary buildCourtScheduleJudiciaryForSessionsUi(final Judiciary judiciary,
                                                                            final CourtSchedule schedule,
                                                                            final String sessionId,
                                                                            final Instant timestamp,
                                                                            final SessionJudiciary sessionJudiciary) {
        final String judiciaryType = isBlank(extractJudiciaryType(sessionJudiciary))
                ? nonNullOrDefault(judiciary.getJudiciaryType())
                : extractJudiciaryType(sessionJudiciary).trim();
        return new CourtScheduleJudiciary()
                .courtScheduleId(sessionId)
                .courtListingProfileId(schedule.getListingProfileId())
                .judiciaryId(judiciary.getId())
                .rotaJudiciaryId(null)
                .titlePrefix(nonNullOrDefault(firstNonEmpty(judiciary.getTitlePrefix(), judiciary.getTitleJudicialPrefix())))
                .forenames(nonNullOrDefault(judiciary.getForenames()))
                .surname(nonNullOrDefault(judiciary.getSurname()))
                .emailAddress(nonNullOrDefault(judiciary.getEmailAddress()))
                .judiciaryType(judiciaryType)
                .position(null)
                .isBenchChairman(Boolean.TRUE.equals(sessionJudiciary.getIsBenchChairman()))
                .isDeputy(Boolean.TRUE.equals(sessionJudiciary.getIsDeputy()))
                .createdOn(uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.toOffsetDateTime(timestamp))
                .updatedOn(uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.toOffsetDateTime(timestamp))
                .active(true);
    }

    @Transactional
    public AssignJudiciariesResponse assignJudiciaries(final AssignJudiciariesRequest request,
                                                       final String executionId,
                                                       final boolean useRepository) {
        final boolean skipValidations = request != null && Boolean.TRUE.equals(request.getSkipValidations());
        final List<JudiciaryAssignment> assignments = Optional.ofNullable(request)
                .map(AssignJudiciariesRequest::getJudiciaries)
                .orElse(emptyList());

        if (isEmpty(assignments)) {
            return new AssignJudiciariesResponse();
        }

        final Map<String, CourtSchedule> sessionsById = fetchSessionsById(assignments);
        final AssignmentResult result = processAssignments(assignments, sessionsById, skipValidations, useRepository);

        // Flush once at the end for EntityManager operations (API calls) - only if there were successful assignments
        if (!useRepository && result.successfulAssignments() > 0) {
            entityManager.flush();
        }

        if (skipValidations && executionId != null) {
            logMissingReferences(result.missingJudiciaryIds(), result.missingSessionIds(), executionId);
        }

        return new AssignJudiciariesResponse()
                .requestedAssignments(result.requestedAssignments())
                .successfulAssignments(result.successfulAssignments())
                .failures(result.failures());
    }

    private Map<String, CourtSchedule> fetchSessionsById(final List<JudiciaryAssignment> assignments) {
        final Set<String> allSessionIds = assignments.stream()
                .filter(Objects::nonNull)
                .flatMap(assignment -> sanitizeSessionIds(assignment.getSessionIds()).stream())
                .collect(Collectors.toCollection(LinkedHashSet::new));

        if (allSessionIds.isEmpty()) {
            return Map.of();
        }

        return courtScheduleRepository.findByCourtScheduleIds(new ArrayList<>(allSessionIds))
                .stream()
                .collect(Collectors.toMap(CourtSchedule::getCourtScheduleId, Function.identity(),
                        (existing, replacement) -> existing));
    }

    private AssignmentResult processAssignments(final List<JudiciaryAssignment> assignments,
                                                final Map<String, CourtSchedule> sessionsById,
                                                final boolean skipValidations,
                                                final boolean useRepository) {
        final Set<String> missingJudiciaryIds = new LinkedHashSet<>();
        final Set<String> missingSessionIds = new LinkedHashSet<>();
        final List<AssignmentFailure> failures = new ArrayList<>();
        final Instant now = Instant.now();

        int requestedAssignments = 0;
        int successfulAssignments = 0;

        for (final JudiciaryAssignment assignment : assignments) {
            if (assignment == null) {
                continue;
            }

            final List<String> sessionIds = sanitizeSessionIds(assignment.getSessionIds());
            if (sessionIds.isEmpty()) {
                continue;
            }

            final String judiciaryId = assignment.getJudiciaryId();
            final Judiciary judiciary = referenceDataMapperService.findById(judiciaryId).orElse(null);

            for (final String sessionId : sessionIds) {
                requestedAssignments++;
                final CourtSchedule schedule = sessionsById.get(sessionId);

                if (shouldSkipAssignment(skipValidations, judiciary, schedule)) {
                    trackMissingData(skipValidations, judiciaryId, sessionId, judiciary, schedule,
                            missingJudiciaryIds, missingSessionIds);
                    continue;
                }

                final AssignmentAttempt attempt = attemptAssignment(judiciary, schedule, sessionId, now, assignment, useRepository);
                if (attempt.successful()) {
                    successfulAssignments++;
                } else {
                    failures.add(attempt.failureDetail());
                }
            }
        }

        return new AssignmentResult(requestedAssignments, successfulAssignments, failures,
                missingJudiciaryIds, missingSessionIds);
    }

    private boolean shouldSkipAssignment(final boolean skipValidations,
                                         final Judiciary judiciary,
                                         final CourtSchedule schedule) {
        if (skipValidations && (judiciary == null || schedule == null)) {
            return true;
        }
        return judiciary == null || schedule == null;
    }

    private void trackMissingData(final boolean skipValidations,
                                  final String judiciaryId,
                                  final String sessionId,
                                  final Judiciary judiciary,
                                  final CourtSchedule schedule,
                                  final Set<String> missingJudiciaryIds,
                                  final Set<String> missingSessionIds) {
        if (!skipValidations) {
            return;
        }

        if (judiciary == null) {
            missingJudiciaryIds.add(judiciaryId);
        }
        if (schedule == null) {
            missingSessionIds.add(sessionId);
        }
    }

    private AssignmentAttempt attemptAssignment(final Judiciary judiciary,
                                                final CourtSchedule schedule,
                                                final String sessionId,
                                                final Instant timestamp,
                                                final JudiciaryAssignment assignment,
                                                final boolean useRepository) {
        final CourtScheduleJudiciary courtScheduleJudiciary = buildCourtScheduleJudiciary(judiciary, schedule, sessionId, timestamp, assignment);
        try {
            final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtScheduleJudiciary entity =
                    CourtScheduleJudiciaryMapper.toEntity(courtScheduleJudiciary);

            if (useRepository) {
                persistEntityWithRepository(entity);
            } else {
                persistEntityWithEntityManager(entity);
            }

            return AssignmentAttempt.success();
        } catch (@SuppressWarnings("PMD.AvoidCatchingGenericException") // Deliberate broad safety net: the two
                // persistence paths (Spring Data `save` vs `EntityManager.merge`) can surface different unchecked
                // exception hierarchies (DataAccessException vs PersistenceException/ConstraintViolationException)
                // depending on `useRepository`, and handleAssignmentException() below inspects the whole cause
                // chain by class-name/message to detect duplicate-key violations regardless of which one occurred.
                // Narrowing to a single exception type would risk missing legitimate duplicate-assignment cases.
                final Exception ex) {
            return handleAssignmentException(ex, judiciary.getId(), sessionId);
        }
    }

    private void persistEntityWithEntityManager(final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtScheduleJudiciary entity) {
        entityManager.merge(entity);
    }

    private void persistEntityWithRepository(final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtScheduleJudiciary entity) {
        courtScheduleJudiciaryRepository.save(entity);
    }

    private AssignmentAttempt handleAssignmentException(final Exception ex,
                                                        final String judiciaryId,
                                                        final String sessionId) {
        if (isDuplicateAssignment(ex)) {
            LOGGER.warn("Skipping duplicate judiciary assignment for judiciaryId {} and sessionId {}", Encode.forJava(judiciaryId), Encode.forJava(sessionId));
            return AssignmentAttempt.failure(judiciaryId, sessionId, AssignmentFailure.ReasonEnum.DUPLICATE_ASSIGNMENT);
        } else {
            LOGGER.error("Unexpected error while assigning judiciary {} to session {}", Encode.forJava(judiciaryId), Encode.forJava(sessionId), ex);
            return AssignmentAttempt.failure(judiciaryId, sessionId, AssignmentFailure.ReasonEnum.PERSISTENCE_ERROR);
        }
    }

    private List<String> sanitizeSessionIds(final List<String> sessionIds) {
        if (isNull(sessionIds)) {
            return emptyList();
        }
        return sessionIds.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !isBlank(value))
                .collect(Collectors.toCollection(LinkedHashSet::new))
                .stream()
                .toList();
    }

    private CourtScheduleJudiciary buildCourtScheduleJudiciary(final Judiciary judiciary,
                                                               final CourtSchedule schedule,
                                                               final String sessionId,
                                                               final Instant timestamp,
                                                               final JudiciaryAssignment assignment) {
        final String rotaJudiciaryId = firstNonEmpty(assignment.getRotaJudiciaryId(),
                firstNonEmpty(judiciary.getCpUserId(), judiciary.getId()));

        return new CourtScheduleJudiciary()
                .courtScheduleId(sessionId)
                .courtListingProfileId(schedule.getListingProfileId())
                .judiciaryId(judiciary.getId())
                .rotaJudiciaryId(rotaJudiciaryId)
                .titlePrefix(nonNullOrDefault(firstNonEmpty(judiciary.getTitlePrefix(), judiciary.getTitleJudicialPrefix())))
                .forenames(nonNullOrDefault(judiciary.getForenames()))
                .surname(nonNullOrDefault(judiciary.getSurname()))
                .emailAddress(nonNullOrDefault(judiciary.getEmailAddress()))
                .judiciaryType(nonNullOrDefault(judiciary.getJudiciaryType()))
                .position(assignment.getPosition())
                .isBenchChairman(assignment.getIsBenchChairman() != null ? assignment.getIsBenchChairman() : false)
                .isDeputy(assignment.getIsDeputy() != null ? assignment.getIsDeputy() : false)
                .createdOn(uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.toOffsetDateTime(timestamp))
                .updatedOn(uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils.toOffsetDateTime(timestamp))
                .active(true);
    }

    private String firstNonEmpty(final String primary, final String fallback) {
        if (!isBlank(primary)) {
            return primary;
        }
        if (!isBlank(fallback)) {
            return fallback;
        }
        return null;
    }

    private String nonNullOrDefault(final String value) {
        return value == null ? "" : value;
    }

    private boolean isDuplicateAssignment(final Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            final String className = current.getClass().getName();
            final String message = current.getMessage() != null ? current.getMessage().toLowerCase(Locale.ROOT) : "";
            if (className.contains("ConstraintViolationException")
                    || className.contains("SQLIntegrityConstraintViolationException")
                    || message.contains("duplicate")
                    || message.contains("unique")
                    || message.contains("constraint")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private void logMissingReferences(final Set<String> missingJudiciaryIds,
                                      final Set<String> missingSessionIds,
                                      final String executionId) {
        if (!missingJudiciaryIds.isEmpty()) {
            final String joined = String.join(", ", missingJudiciaryIds);
            LOGGER.warn("Missing judiciary ids for assignment (skipValidations=true): {}", Encode.forJava(joined));
            final RotaProcessLog log = rotaProcessLog()
                    .withExecutionId(executionId)
                    .withErrorCode(MissingDataError.JUDICIARY_ID_NOT_FOUND_ASSIGNMENT.code())
                    .withErrorText(MissingDataError.JUDICIARY_ID_NOT_FOUND_ASSIGNMENT.format(joined))
                    .build();
            rotaProcessLogService.saveRotaProcessLog(log);
        }
        if (!missingSessionIds.isEmpty()) {
            final String joined = String.join(", ", missingSessionIds);
            LOGGER.warn("Missing session ids for assignment (skipValidations=true): {}", Encode.forJava(joined));
            final RotaProcessLog log = rotaProcessLog()
                    .withExecutionId(executionId)
                    .withErrorCode(MissingDataError.SESSION_ID_NOT_FOUND_ASSIGNMENT.code())
                    .withErrorText(MissingDataError.SESSION_ID_NOT_FOUND_ASSIGNMENT.format(joined))
                    .build();
            rotaProcessLogService.saveRotaProcessLog(log);
        }
    }

    private record AssignmentResult(int requestedAssignments,
                                    int successfulAssignments,
                                    List<AssignmentFailure> failures,
                                    Set<String> missingJudiciaryIds,
                                    Set<String> missingSessionIds) {
    }

    private record AssignmentAttempt(boolean successful, AssignmentFailure failureDetail) {

        /* default */ static AssignmentAttempt success() {
            return new AssignmentAttempt(true, null);
        }

        /* default */ static AssignmentAttempt failure(final String judiciaryId,
                                         final String sessionId,
                                         final AssignmentFailure.ReasonEnum reason) {
            return new AssignmentAttempt(false, new AssignmentFailure()
                    .judiciaryId(judiciaryId)
                    .sessionId(sessionId)
                    .reason(reason));
        }
    }
}