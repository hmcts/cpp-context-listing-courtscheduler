package uk.gov.moj.cpp.courtscheduler.api.validator;

import org.springframework.stereotype.Service;

import static java.lang.String.format;
import static java.util.Objects.isNull;
import static jakarta.json.Json.createObjectBuilder;
import static jakarta.json.JsonValue.EMPTY_JSON_OBJECT;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static uk.gov.moj.cpp.courtscheduler.api.ApiConstants.CANNOT_BE_NULL;
import static uk.gov.moj.cpp.courtscheduler.api.ApiConstants.END_DATE_IS_IN_BAD_FORMAT;
import static uk.gov.moj.cpp.courtscheduler.api.ApiConstants.ERROR_MESSAGE;
import static uk.gov.moj.cpp.courtscheduler.api.ApiConstants.EXACT_HEARING_START_DATETIME_IS_IN_BAD_FORMAT;
import static uk.gov.moj.cpp.courtscheduler.api.ApiConstants.MANDATORY_SEARCH_CRITERIA;
import static uk.gov.moj.cpp.courtscheduler.api.ApiConstants.START_DATE_AFTER_END_DATE;
import static uk.gov.moj.cpp.courtscheduler.api.ApiConstants.START_DATE_IS_IN_BAD_FORMAT;

import org.springframework.web.server.ResponseStatusException;
// (removed) use java.time.LocalDate directly
import uk.gov.moj.cpp.courtscheduler.common.Jurisdiction;
import uk.gov.moj.cpp.courtscheduler.common.service.ReferenceDataCache;
import uk.gov.moj.cpp.courtscheduler.exception.ExtendMultidayHearingException;
import uk.gov.moj.cpp.courtscheduler.exception.ExtendMultidayHearingException.ErrorCode;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CrownSearchAndBookRequest;
import uk.gov.moj.cpp.courtscheduler.openapi.model.HearingSlot;
import uk.gov.moj.cpp.courtscheduler.domain.HearingSlotRequestParam;
import uk.gov.moj.cpp.courtscheduler.openapi.model.MagsSearchAndBookRequest;
import uk.gov.moj.cpp.courtscheduler.openapi.model.MoveHearingToPastDateRequest;
import uk.gov.moj.cpp.courtscheduler.domain.RequestParameterConstant;
import uk.gov.moj.cpp.courtscheduler.openapi.model.RequestedCourtSchedule;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;

import jakarta.inject.Inject;
import jakarta.json.JsonObject;

import org.owasp.encoder.Encode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class HearingSlotsApiValidator {
    private static final Logger LOGGER = LoggerFactory.getLogger(HearingSlotsApiValidator.class.getName());

   /* package */ static final String SHOULD_BE_ENTERED = " should be entered";

   /* package */ static final String MAGS_COURT_SCHEDULE_ID_NOT_ALLOWED =
            "courtScheduleId is not permitted on mags.search.and.book — Magistrates bookings never anchor on a courtScheduleId";

    @Inject
    private CourtScheduleRepository courtScheduleRepository;

    @Inject
    private ReferenceDataCache referenceDataCache;

    @SuppressWarnings("squid:MethodCyclomaticComplexity")
    public JsonObject getHearingSlotsValidation(final HearingSlotRequestParam hearingSlotRequestParam) {

        LOGGER.info("Validating GET Hearing Slot input : {}", hearingSlotRequestParam);

        if (isBlank(hearingSlotRequestParam.panel())) {
            return getMessage(RequestParameterConstant.PANEL.getLabel());
        }

        if (isBlank(hearingSlotRequestParam.sessionStartDate())) {
            return getMessage(RequestParameterConstant.SESSION_START_DATE.getLabel());
        } else if (isInvalidDateFormat(hearingSlotRequestParam.sessionStartDate())) {
            return getMessage(format(START_DATE_IS_IN_BAD_FORMAT, hearingSlotRequestParam.sessionStartDate()));
        }

        if (isBlank(hearingSlotRequestParam.sessionEndDate())) {
            return getMessage(RequestParameterConstant.SESSION_END_DATE.getLabel());
        } else if (isInvalidDateFormat(hearingSlotRequestParam.sessionEndDate())) {
            return getMessage(format(END_DATE_IS_IN_BAD_FORMAT, hearingSlotRequestParam.sessionEndDate()));
        }

        // Validate startDate <= endDate
        final java.time.LocalDate start = java.time.LocalDate.parse(hearingSlotRequestParam.sessionStartDate());
        final java.time.LocalDate end = java.time.LocalDate.parse(hearingSlotRequestParam.sessionEndDate());
        if (end.isBefore(start)) {
            return buildErrorResponse(START_DATE_AFTER_END_DATE);
        }

        validateHearingStartTime(hearingSlotRequestParam.hearingStartTime());

        if (!isValidInstant(hearingSlotRequestParam.exactHearingStartDateTime())) {
            return getMessage(format(EXACT_HEARING_START_DATETIME_IS_IN_BAD_FORMAT, hearingSlotRequestParam.exactHearingStartDateTime()));
        }

        if (isBlank(hearingSlotRequestParam.oucodeL2Code()) && isBlank(hearingSlotRequestParam.ouCode())) {
            return getMessage("Either " + RequestParameterConstant.OU_LEVEL2.getLabel() + " or " +
                    RequestParameterConstant.OU_CODE.getLabel() + SHOULD_BE_ENTERED);
        }

        if (isBlank(hearingSlotRequestParam.pageSize())) {
            return getMessage(RequestParameterConstant.PAGE_SIZE.getLabel());
        }

        if (isBlank(hearingSlotRequestParam.pageNumber())) {
            return getMessage(RequestParameterConstant.PAGE_NUMBER.getLabel());
        }

        final JsonObject jurisdictionError = validateJurisdiction(hearingSlotRequestParam.jurisdiction());
        if (jurisdictionError != EMPTY_JSON_OBJECT) {
            return jurisdictionError;
        }

        return EMPTY_JSON_OBJECT;
    }

    private JsonObject validateJurisdiction(final String jurisdiction) {
        if (isNotBlank(jurisdiction)) {
            try {
                Jurisdiction.valueOf(jurisdiction);
            } catch (final IllegalArgumentException e) {
                return buildErrorResponse(format("Invalid jurisdiction value: %s. Must be CROWN or MAGISTRATES", jurisdiction));
            }
        }
        return EMPTY_JSON_OBJECT;
    }

    public JsonObject listHearingSlotsValidation(final List<HearingSlot> hearingSlots) {

        LOGGER.info("Validating list Hearing Slots input : {}", hearingSlots);

        for (final HearingSlot hearingSlot : hearingSlots) {
            final List<RequestedCourtSchedule> schedules = hearingSlot.getCourtScheduleIds();

            for (final RequestedCourtSchedule requestedCourtSchedule : schedules) {
                final CourtSchedule cs = courtScheduleRepository.findBy(requestedCourtSchedule.getCourtScheduleId());

                if (isNull(cs)) {
                    return buildErrorResponse("Requested CourSchedule not found. Id: " + requestedCourtSchedule.getCourtScheduleId());
                }

                if (invalidDuration(requestedCourtSchedule, cs)) {
                    return buildErrorResponse("No duration supplied for requested CourtSchedule: " + requestedCourtSchedule.getCourtScheduleId());
                }
            }
        }

        return EMPTY_JSON_OBJECT;
    }


    private boolean invalidDuration(final RequestedCourtSchedule schedule, final CourtSchedule cs) {
        return !cs.isSlotBased() && isNull(schedule.getDurationInMinutes());
    }

    private void validateHearingStartTime(final String hearingStartTime) {
        if (isNotBlank(hearingStartTime)) {
            parseHearingStartTime(hearingStartTime);
        }
    }

    private ZonedDateTime parseHearingStartTime(final String hearingStartTime) {
        try {
            return ZonedDateTime.parse(hearingStartTime);
        } catch (final DateTimeParseException e) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, format("Invalid hearingStartTime: %s and exception %s ", hearingStartTime, e.getMessage()));
        }
    }

    private boolean isInvalidDateFormat(final String date) {
        return parseDate(date).isEmpty();
    }

    private Optional<java.time.LocalDate> parseDate(final String date) {
        try {
            return Optional.of(java.time.LocalDate.parse(date));
        } catch (final DateTimeParseException ignored) {
            LOGGER.debug("Invalid date string for hearing-slots validation (expected for bad input): {}", date);
            return Optional.empty();
        }
    }

    private boolean isValidInstant(final String date) {
        if(date == null){
            return true;
        }
        return parseInstant(date).isPresent();
    }

    private Optional<Instant> parseInstant(final String date) {
        try {
            return Optional.of(Instant.parse(date));
        } catch (final DateTimeParseException ignored) {
            LOGGER.debug("Invalid instant string for hearing-slots validation (expected for bad input): {}", date);
            return Optional.empty();
        }
    }

    private JsonObject getMessage(final String value) {
        return buildErrorResponse(MANDATORY_SEARCH_CRITERIA + value + CANNOT_BE_NULL);
    }

    // ─── SPRDT-1089: validations for the resource-based booking engine (Phase 1) ──
    // Stubs only — Stage 5 implements. HearingSlotsApiValidatorTest defines the contract.

    /**
     * Validates a {@code courtscheduler.crown.search.and.book} request (SPRDT-1089, AC1/AC2/AC3/AC6).
     *
     * <p>{@code hearingId} and {@code hearingDate} are mandatory. {@code courtScheduleId} is an OPTIONAL
     * anchor — its presence (single- or multi-day) is always valid. Returns {@code EMPTY_JSON_OBJECT}
     * when valid; otherwise a {@code {errorMessage: ...}} object the handler surfaces as HTTP 400.</p>
     */
    public JsonObject crownSearchAndBookValidation(final CrownSearchAndBookRequest request) {
        LOGGER.info("Validating crownSearchAndBook: hearingId={}, courtCentreId={}, hearingDate={}, durationInMinutes={}, courtScheduleId={}",
                Encode.forJava(request.getHearingId()), Encode.forJava(request.getCourtCentreId()), request.getHearingDate(),
                request.getDurationInMinutes(), Encode.forJava(request.getCourtScheduleId()));

        if (isBlank(request.getHearingId())) {
            return getMessage(RequestParameterConstant.HEARING_ID.getLabel());
        }
        if (request.getHearingDate() == null) {
            return getMessage("hearingDate");
        }
        if (isBlank(request.getCourtCentreId())) {
            return getMessage(RequestParameterConstant.COURT_CENTRE.getLabel() + SHOULD_BE_ENTERED);
        }
        return EMPTY_JSON_OBJECT;
    }

    /**
     * Throws {@link ExtendMultidayHearingException} with {@code COURTROOM_NOT_FOUND} when a
     * {@code courtRoomId} is supplied in the request but does not belong to the named
     * {@code courtCentreId} in reference data (SPRDT-1673).
     *
     * <p>When no {@code courtRoomId} is supplied (DRAFT request) the method is a no-op.</p>
     */
    public void crownCourtRoomRefusal(final CrownSearchAndBookRequest request) {
        final String courtRoomId = request.getCourtRoomId();
        if (courtRoomId == null || courtRoomId.isBlank()) {
            return;
        }
        final String courtCentreId = request.getCourtCentreId();
        final boolean roomBelongsToCentre = referenceDataCache
                .getCpCourtRoomByCourtRoomIdAndCourtCentreId(courtRoomId, courtCentreId)
                .isPresent();
        if (!roomBelongsToCentre) {
            throw new ExtendMultidayHearingException(ErrorCode.COURTROOM_NOT_FOUND,
                    "Courtroom " + courtRoomId + " does not belong to court centre " + courtCentreId);
        }
    }

    /**
     * Validates a {@code courtscheduler.mags.search.and.book} request (SPRDT-1089, AC4/AC5).
     *
     * <p>{@code hearingId} and {@code hearingDate} are mandatory. MAGS NEVER anchors, so a supplied
     * {@code courtScheduleId} is rejected. Returns {@code EMPTY_JSON_OBJECT} when valid.</p>
     */
    public JsonObject magsSearchAndBookValidation(final MagsSearchAndBookRequest request) {
        LOGGER.info("Validating magsSearchAndBook: hearingId={}, courtCentreId={}, hearingDate={}, durationInMinutes={}, isPolice={}",
                Encode.forJava(request.getHearingId()), Encode.forJava(request.getCourtCentreId()), request.getHearingDate(),
                request.getDurationInMinutes(), request.getIsPolice());

        if (isBlank(request.getHearingId())) {
            return getMessage(RequestParameterConstant.HEARING_ID.getLabel());
        }
        if (request.getHearingDate() == null) {
            return getMessage("hearingDate");
        }
        if (isBlank(request.getCourtCentreId())) {
            return getMessage(RequestParameterConstant.COURT_CENTRE.getLabel() + SHOULD_BE_ENTERED);
        }
        if (request.getCourtScheduleId() != null && !request.getCourtScheduleId().isBlank()) {
            return buildErrorResponse(MAGS_COURT_SCHEDULE_ID_NOT_ALLOWED);
        }
        return EMPTY_JSON_OBJECT;
    }

    /**
     * Validates a {@code courtscheduler.move-hearing-to-past-date} request (SPRDT-1089, AC7;
     * courtRoomId/startTime added to mirror main's stricter required set).
     *
     * <p>{@code hearingId}, {@code jurisdiction}, {@code courtRoomId} and {@code startDate}
     * (derived from {@code startTime}) are mandatory. {@code courtScheduleId} is an OPTIONAL CROWN
     * anchor. Every move without that anchor also needs the {@code startTime} instant itself (its
     * session lookup uses the time-of-day), and a window must be complete ({@code startTime} and {@code endTime} both
     * present) and not reversed (SPRDT-1447). Returns {@code EMPTY_JSON_OBJECT} when valid. The
     * past-only rule is enforced before validation, in {@code CourtSchedulerApi}.</p>
     */
    public JsonObject moveHearingToPastDateValidation(final MoveHearingToPastDateRequest request) {
        LOGGER.info("Validating moveHearingToPastDate: hearingId={}, courtCentreId={}, courtRoomId={}, jurisdiction={}, startDate={}",
                Encode.forJava(request.getHearingId()), Encode.forJava(request.getCourtCentreId()), Encode.forJava(request.getCourtRoomId()),
                request.getJurisdiction(), request.getStartDate());

        if (isBlank(request.getHearingId())) {
            return getMessage(RequestParameterConstant.HEARING_ID.getLabel());
        }
        if (isBlank(request.getJurisdiction())) {
            return getMessage("jurisdiction");
        }
        if (isBlank(request.getCourtRoomId())) {
            return getMessage("courtRoomId");
        }
        if (request.getStartDate() == null) {
            return getMessage("startTime");
        }
        if (request.getEndDate() != null && request.getEndDate().isBefore(request.getStartDate())) {
            return buildErrorResponse("endDate must not be before startDate");
        }
        // Every move looks the session up by the startTime time-of-day, so the instant itself is required.
        if (isBlank(request.getStartTime())) {
            return getMessage("startTime");
        }
        if (isBlank(request.getStartTime()) != isBlank(request.getEndTime())) {
            return buildErrorResponse("startTime and endTime must both be supplied");
        }
        if (!isBlank(request.getStartTime())
                && ZonedDateTime.parse(request.getEndTime()).isBefore(ZonedDateTime.parse(request.getStartTime()))) {
            return buildErrorResponse("endTime must not be before startTime");
        }
        return EMPTY_JSON_OBJECT;
    }

    private JsonObject buildErrorResponse(final String errorMessage) {
        return createObjectBuilder()
                .add(ERROR_MESSAGE, errorMessage)
                .build();
    }
}
