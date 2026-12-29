package uk.gov.moj.cpp.courtscheduler.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.json.Json;
import jakarta.json.JsonReader;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;
import jakarta.servlet.http.HttpServletRequest;
import java.io.StringReader;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import uk.gov.moj.cpp.courtscheduler.api.converter.AllocatedSlotConverter;
import uk.gov.moj.cpp.courtscheduler.api.converter.HearingSlotRequestParamConverter;
import uk.gov.moj.cpp.courtscheduler.api.service.SlotsSearchService;
import uk.gov.moj.cpp.courtscheduler.api.service.SlotsUpdateService;
import uk.gov.moj.cpp.courtscheduler.api.validator.HearingSlotsApiValidator;
import uk.gov.moj.cpp.courtscheduler.api.validator.ValidationException;
import uk.gov.moj.cpp.courtscheduler.common.service.AllocatedListingService;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedSlot;
import uk.gov.moj.cpp.courtscheduler.domain.HearingSlotRequestParam;
import uk.gov.moj.cpp.courtscheduler.domain.RequestParameterConstant;
import uk.gov.moj.cpp.courtscheduler.openapi.api.HearingslotsOpenApi;

import static uk.gov.moj.cpp.courtscheduler.api.ApiConstants.MIN_AVAILABLE_SLOTS_NOT_A_WHOLE_NUMBER;

/**
 * Implements {@link HearingslotsOpenApi} — replaces the legacy {@code @Handles} for
 * {@code courtscheduler.update.hearing.slots} and {@code courtscheduler.get.hearing.slots}
 * (+ {@code courtscheduler.get.hearing.ids} via Accept negotiation).
 *
 * <p>The SPRDT-1089 reshape moved the booking family to {@code POST /hearings/{hearingId}}
 * (see {@link CourtSchedulerApi}) and slot release to {@code DELETE /sessions/{hearingId}};
 * {@code /searchupdate/hearingslots} and {@code /searchlist/hearingslots} were removed
 * from the contract.</p>
 */
@RestController
public class HearingSlotsApi implements HearingslotsOpenApi {

    private static final Logger LOG = LoggerFactory.getLogger(HearingSlotsApi.class);
    // CRA-469: a constant, because PMD rejects a literal in the if/else that now picks the search
    private static final String GET_HEARING_IDS_ACCEPT = "application/vnd.courtscheduler.get.hearing.ids+json";
    // CRA-469: Spring's Integer binding reads "2 5" as 25 and "0x19" as hex, so the raw value is checked as plain decimal
    private static final String MIN_AVAILABLE_SLOTS = RequestParameterConstant.MIN_AVAILABLE_SLOTS.getLabel();
    private static final Pattern DECIMAL_INTEGER = Pattern.compile("^-?[0-9]+$");

    private final SlotsUpdateService slotsUpdateService;
    private final SlotsSearchService slotsSearchService;
    private final AllocatedListingService allocatedListingService;
    private final HearingSlotsApiValidator hearingSlotsApiValidator;
    private final AllocatedSlotConverter allocatedSlotConverter;
    private final HearingSlotRequestParamConverter hearingSlotRequestParamConverter;
    private final ObjectMapper objectMapper;

    public HearingSlotsApi(final SlotsUpdateService slotsUpdateService,
                           final SlotsSearchService slotsSearchService,
                           final AllocatedListingService allocatedListingService,
                           final HearingSlotsApiValidator hearingSlotsApiValidator,
                           final AllocatedSlotConverter allocatedSlotConverter,
                           final HearingSlotRequestParamConverter hearingSlotRequestParamConverter,
                           final ObjectMapper objectMapper) {
        this.slotsUpdateService = slotsUpdateService;
        this.slotsSearchService = slotsSearchService;
        this.allocatedListingService = allocatedListingService;
        this.hearingSlotsApiValidator = hearingSlotsApiValidator;
        this.allocatedSlotConverter = allocatedSlotConverter;
        this.hearingSlotRequestParamConverter = hearingSlotRequestParamConverter;
        this.objectMapper = objectMapper;
    }

    private String toJson(final Map<String, Object> body) {
        try {
            return body == null ? "{}" : objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid request body", e);
        }
    }

    private JsonObject toJsonObject(final Map<String, Object> body) {
        try (JsonReader reader = Json.createReader(new StringReader(toJson(body)))) {
            return reader.readObject();
        }
    }

    /** PUT /hearingslots — allocate hearing slots. */
    @Override
    public ResponseEntity<uk.gov.moj.cpp.courtscheduler.openapi.model.CourtschedulerUpdateHearingSlotsResponse> putUpdateHearingSlots(
            final uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedSlots body) {
        LOG.info("courtscheduler.update.hearing.slots: {}", body);
        final List<AllocatedSlot> slots = allocatedSlotConverter.convert(writeValueAsJson(body)).getHearingSlots();
        final JsonObject schedules = slotsUpdateService.update(slots);
        return ResponseEntity.ok(objectMapper.convertValue(
                uk.gov.moj.cpp.courtscheduler.config.JsonValueConverter.toMap(schedules),
                uk.gov.moj.cpp.courtscheduler.openapi.model.CourtschedulerUpdateHearingSlotsResponse.class));
    }

    private String writeValueAsJson(final Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid request body", e);
        }
    }

    /** GET /hearingslots — search hearing slots / hearing ids (depending on Accept). */
    @Override
    public ResponseEntity<Map<String, Object>> getHearingSlots(final String panel,
                                                               final String sessionStartDate,
                                                               final String sessionEndDate,
                                                               final String pageSize,
                                                               final String pageNumber,
                                                               final String jurisdiction,
                                                               final String exactHearingStartDateTime,
                                                               final String oucodeL2Code,
                                                               final String ouCode,
                                                               final String courtRoomId,
                                                               final String courtRoomNumber,
                                                               final String businessType,
                                                               final String courtSession,
                                                               final String isSlotBased,
                                                               final String hearingStartTime,
                                                               final String availableDurationMins,
                                                               final Boolean showOverbookedSlots,
                                                               final String status,
                                                               final Integer minAvailableSlots) { // CRA-469
        final HttpServletRequest request = currentRequest();
        checkRawMinAvailableSlots(request); // CRA-469
        final Map<String, Object> qp = new LinkedHashMap<>();
        qp.put("panel", panel);
        qp.put("sessionStartDate", sessionStartDate);
        qp.put("sessionEndDate", sessionEndDate);
        qp.put("pageSize", pageSize);
        qp.put("pageNumber", pageNumber);
        qp.put("jurisdiction", jurisdiction);
        if (exactHearingStartDateTime != null) { qp.put("exactHearingStartDateTime", exactHearingStartDateTime); }
        if (oucodeL2Code != null) { qp.put("oucodeL2Code", oucodeL2Code); }
        if (ouCode != null) { qp.put("ouCode", ouCode); }
        if (courtRoomId != null) { qp.put("courtRoomId", courtRoomId); }
        if (courtRoomNumber != null) { qp.put("courtRoomNumber", courtRoomNumber); }
        if (businessType != null) { qp.put("businessType", businessType); }
        if (courtSession != null) { qp.put("courtSession", courtSession); }
        if (isSlotBased != null) { qp.put("isSlotBased", isSlotBased); }
        if (hearingStartTime != null) { qp.put("hearingStartTime", hearingStartTime); }
        if (availableDurationMins != null) { qp.put("availableDurationMins", availableDurationMins); }
        if (showOverbookedSlots != null) { qp.put("showOverbookedSlots", showOverbookedSlots.toString()); }
        if (status != null) { qp.put("status", status); }
        // CRA-469: kept as a string in the map, like every other parameter
        if (minAvailableSlots != null) { qp.put(MIN_AVAILABLE_SLOTS, minAvailableSlots.toString()); }

        final HearingSlotRequestParam param = hearingSlotRequestParamConverter.convert(toJsonObject(qp));

        final JsonObject validate = hearingSlotsApiValidator.getHearingSlotsValidation(param);
        if (!validate.isEmpty()) {
            throw new ValidationException(validate);
        }

        final String accept = request == null ? null : request.getHeader("Accept");
        final JsonObject result;
        if (GET_HEARING_IDS_ACCEPT.equals(accept)) {
            result = allocatedListingService.getHearingIds(param);
        } else if (param.minAvailableSlots() == null) {
            result = slotsSearchService.search(param);
        } else {
            // CRA-469: through the proxy, so the REPEATABLE READ annotation applies
            result = slotsSearchService.searchWithMinAvailableSlots(param);
        }
        return ResponseEntity.ok(jsonObjectAsMap(result));
    }

    private static HttpServletRequest currentRequest() {
        final ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return null;
        }
        return attrs.getRequest();
    }

    /**
     * CRA-469: a sent, non-blank minAvailableSlots must be plain decimal digits (an optional leading
     * '-' still reaches the validator's "1 or more" rule) and fit an int. Blank stays "not sent".
     */
    private static void checkRawMinAvailableSlots(final HttpServletRequest request) {
        if (request == null) {
            return;
        }
        final String raw = request.getParameter(MIN_AVAILABLE_SLOTS);
        if (raw == null || raw.isBlank()) {
            return;
        }
        if (!DECIMAL_INTEGER.matcher(raw).matches() || !fitsInt(raw)) {
            throw new ValidationException(Json.createObjectBuilder()
                    .add("errorMessage", MIN_AVAILABLE_SLOTS_NOT_A_WHOLE_NUMBER)
                    .build());
        }
    }

    private static boolean fitsInt(final String decimal) {
        return new BigInteger(decimal).bitLength() < Integer.SIZE;
    }

    /** Top-level flatten so the response shape matches the legacy {@code envelope.payload} body. */
    private static Map<String, Object> jsonObjectAsMap(final JsonObject obj) {
        final Map<String, Object> out = new LinkedHashMap<>();
        if (obj != null) {
            for (final Map.Entry<String, JsonValue> e : obj.entrySet()) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

}
