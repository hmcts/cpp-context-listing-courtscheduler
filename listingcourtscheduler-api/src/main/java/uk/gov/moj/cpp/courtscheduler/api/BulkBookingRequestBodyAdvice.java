package uk.gov.moj.cpp.courtscheduler.api;

import uk.gov.moj.cpp.courtscheduler.api.validator.ValidationException;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtschedulerCreateUnconfirmedBookingsBulk;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.json.Json;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/**
 * LPT-2770 Part A: refuses a POST /unconfirmedBookings/bulk body whose {@code numberOfSlots}, or
 * non-null {@code duration}, is not a JSON integer, before it is bound. Binding alone would read
 * {@code 1.5} into the generated {@code Integer} field as 1, and the controller could not tell;
 * the schema filter catches it too, but passes a request through when it cannot load the schema.
 *
 * <p>Active only for the bulk request type, so no other endpoint is touched. Missing fields,
 * ranges and strings stay with the controller; malformed JSON is left to the normal binding,
 * which already answers 400.
 */
@ControllerAdvice
public class BulkBookingRequestBodyAdvice extends RequestBodyAdviceAdapter {

    private static final String ERROR_MESSAGE = "errorMessage";
    private static final String NUMBER_OF_SLOTS = "numberOfSlots";
    private static final String DURATION = "duration";
    private static final String REQUEST_ID = "requestId";
    private static final String COURT_SCHEDULE_ID = "courtScheduleId";
    private static final String HEARING_START_TIME = "hearingStartTime";

    private final ObjectMapper objectMapper;

    public BulkBookingRequestBodyAdvice(final ObjectMapper objectMapper) {
        super();
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(final MethodParameter methodParameter, final Type targetType,
                            final Class<? extends HttpMessageConverter<?>> converterType) {
        return CourtschedulerCreateUnconfirmedBookingsBulk.class.equals(targetType);
    }

    @Override
    public HttpInputMessage beforeBodyRead(final HttpInputMessage inputMessage, final MethodParameter parameter,
                                           final Type targetType,
                                           final Class<? extends HttpMessageConverter<?>> converterType)
            throws IOException {
        final byte[] body;
        try (InputStream in = inputMessage.getBody()) {
            body = in.readAllBytes();
        }
        final JsonNode tree = readTreeOrNull(body);
        if (tree != null && tree.isObject()) {
            refuseUnlessIntegral(tree.get(NUMBER_OF_SLOTS), NUMBER_OF_SLOTS);
            refuseUnlessIntegral(tree.get(DURATION), DURATION);
            refuseUnlessText(tree.get(REQUEST_ID), REQUEST_ID);
            refuseUnlessText(tree.get(COURT_SCHEDULE_ID), COURT_SCHEDULE_ID);
            refuseUnlessText(tree.get(HEARING_START_TIME), HEARING_START_TIME);
        }
        return new CachedInputMessage(body, inputMessage.getHeaders());
    }

    private JsonNode readTreeOrNull(final byte[] body) {
        if (body.length == 0) {
            return null;
        }
        try {
            return objectMapper.readTree(body);
        } catch (final IOException malformed) {
            // Left to the normal binding, which answers 400 for malformed JSON.
            return null;
        }
    }

    private static void refuseUnlessIntegral(final JsonNode value, final String field) {
        if (value != null && !value.isNull() && !value.isIntegralNumber()) {
            throw new ValidationException(Json.createObjectBuilder()
                    .add(ERROR_MESSAGE, field + " must be a whole number")
                    .build());
        }
    }

    /**
     * LPT-2770 Part A: binding would coerce a number or boolean into the generated String field
     * (e.g. requestId 123 becomes "123"), so a non-string value is refused here, as the schema does.
     */
    private static void refuseUnlessText(final JsonNode value, final String field) {
        if (value != null && !value.isNull() && !value.isTextual()) {
            throw new ValidationException(Json.createObjectBuilder()
                    .add(ERROR_MESSAGE, field + " must be a string")
                    .build());
        }
    }

    /** The bytes already read, handed on for normal binding. */
    private static final class CachedInputMessage implements HttpInputMessage {

        private final byte[] body;
        private final HttpHeaders headers;

        private CachedInputMessage(final byte[] body, final HttpHeaders headers) {
            this.body = body;
            this.headers = headers;
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(body);
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }
    }
}
