package uk.gov.moj.cpp.courtscheduler.common.logging;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.util.regex.Pattern;

/**
 * Log argument that renders a request or response object as one line of JSON.
 * Rendering happens only when the log line is written.
 */
public final class CompactJson {

    /* package */ static final int MAX_LENGTH = 10_000;

    private static final Pattern LINE_BREAKS = Pattern.compile("\\s*[\\r\\n]+\\s*");
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    private final Object value;

    private CompactJson(final Object value) {
        this.value = value;
    }

    public static CompactJson from(final Object value) {
        return new CompactJson(value);
    }

    @Override
    public String toString() {
        final String singleLine = LINE_BREAKS.matcher(render()).replaceAll(" ");
        if (singleLine.length() <= MAX_LENGTH) {
            return singleLine;
        }
        return singleLine.substring(0, MAX_LENGTH) + "...(truncated, " + singleLine.length() + " chars)";
    }

    private String render() {
        if (value instanceof CharSequence) {
            return value.toString();
        }
        try {
            return MAPPER.writeValueAsString(value);
        } catch (final JsonProcessingException e) {
            return String.valueOf(value);
        }
    }
}
