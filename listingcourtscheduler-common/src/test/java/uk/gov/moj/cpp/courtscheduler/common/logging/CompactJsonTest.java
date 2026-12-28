package uk.gov.moj.cpp.courtscheduler.common.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedSlot;
import uk.gov.moj.cpp.courtscheduler.openapi.model.MagsSearchAndBookRequest;

class CompactJsonTest {

    private static final String HEARING_ID = "985698bb-a425-4f48-b5a5-f0c9ff6266e3";

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void generatedModelPrintsOverSeveralLinesOnItsOwn() {
        assertTrue(slot().toString().contains("\n"));
    }

    @Test
    void generatedModelIsRenderedAsOneLineOfJson() throws Exception {
        final String rendered = CompactJson.from(slot()).toString();

        assertFalse(rendered.contains("\n"));
        final JsonNode json = mapper.readTree(rendered);
        assertEquals(HEARING_ID, json.get("hearingId").asText());
        assertEquals(20, json.get("duration").asInt());
    }

    @Test
    void listOfGeneratedModelsIsRenderedAsOneLineOfJson() throws Exception {
        final String rendered = CompactJson.from(List.of(slot(), slot())).toString();

        assertFalse(rendered.contains("\n"));
        assertEquals(2, mapper.readTree(rendered).size());
    }

    @Test
    void datesAreRenderedAsText() throws Exception {
        final MagsSearchAndBookRequest request = new MagsSearchAndBookRequest()
                .hearingId(HEARING_ID)
                .hearingDate(LocalDate.of(2026, 12, 21));

        final JsonNode json = mapper.readTree(CompactJson.from(request).toString());

        assertEquals("2026-12-21", json.get("hearingDate").asText());
    }

    @Test
    void nullFieldsAreLeftOut() throws Exception {
        final JsonNode json = mapper.readTree(CompactJson.from(slot()).toString());

        assertFalse(json.has("courtScheduleId"));
    }

    @Test
    void mapIsRenderedAsJson() throws Exception {
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("hearingId", HEARING_ID);
        body.put("durationInMinutes", 30);

        assertEquals("{\"hearingId\":\"" + HEARING_ID + "\",\"durationInMinutes\":30}", CompactJson.from(body).toString());
    }

    @Test
    void lineBreakInsideAValueStaysEscaped() throws Exception {
        final Map<String, Object> body = Map.of("reason", "first\nsecond");

        final String rendered = CompactJson.from(body).toString();

        assertFalse(rendered.contains("\n"));
        assertEquals("first\nsecond", mapper.readTree(rendered).get("reason").asText());
    }

    @Test
    void textIsCollapsedToOneLine() {
        assertEquals("{ \"a\": 1 }", CompactJson.from("{\n  \"a\": 1\n}").toString());
    }

    @Test
    void objectThatCannotBeSerialisedFallsBackToItsOwnTextOnOneLine() {
        assertEquals("first second", CompactJson.from(new SelfReferencing()).toString());
    }

    @Test
    void nullIsRenderedAsNull() {
        assertEquals("null", CompactJson.from(null).toString());
    }

    @Test
    void longOutputIsCutAndSaysSo() {
        final String rendered = CompactJson.from("x".repeat(CompactJson.MAX_LENGTH + 50)).toString();

        assertTrue(rendered.startsWith("x".repeat(CompactJson.MAX_LENGTH) + "..."));
        assertTrue(rendered.endsWith("(truncated, " + (CompactJson.MAX_LENGTH + 50) + " chars)"));
    }

    private static AllocatedSlot slot() {
        return new AllocatedSlot().hearingId(HEARING_ID).duration(20);
    }

    private static final class SelfReferencing {
        public SelfReferencing getSelf() {
            return this;
        }

        @Override
        public String toString() {
            return "first\n   second";
        }
    }
}
