package uk.gov.moj.cpp.courtscheduler.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import uk.gov.moj.cpp.courtscheduler.api.service.JudiciaryAvailabilityService;
import uk.gov.moj.cpp.courtscheduler.api.service.SlotsUpdateService;
import uk.gov.moj.cpp.courtscheduler.api.validator.HearingSlotsApiValidator;
import uk.gov.moj.cpp.courtscheduler.api.validator.JudiciaryAvailabilityRuleApiValidator;
import uk.gov.moj.cpp.courtscheduler.domain.MagsSearchAndBookResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AddJudiciaryAvailabilityRuleRequest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.json.Json;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;

class RequestPayloadLoggingApiTest {

    private static final String MAGS_SEARCH_AND_BOOK = "application/vnd.courtscheduler.mags.search.and.book+json";
    private static final String HEARING_ID = "985698bb-a425-4f48-b5a5-f0c9ff6266e3";
    private static final String COURT_CENTRE_ID = "f8254db1-1683-483e-afb3-b87fde5a0a26";
    private static final String JUDICIARY_ID = "0f0e9a3c-2b1d-4c5e-8f7a-6b5c4d3e2f1a";
    private static final String BODY_MARKER = "body=";

    private final ObjectMapper mapper = new ObjectMapper();
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Logger attachedTo;

    @AfterEach
    void detachAppender() {
        attachedTo.detachAppender(appender);
    }

    @Test
    void searchAndBookLogsRequestAndResponseEachAsOneLineOfJson() throws Exception {
        final SlotsUpdateService slotsUpdateService = mock(SlotsUpdateService.class);
        final HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getContentType()).thenReturn(MAGS_SEARCH_AND_BOOK);
        when(slotsUpdateService.magsSearchAndBook(any())).thenReturn(new MagsSearchAndBookResponse(HEARING_ID, List.of()));
        final CourtSchedulerApi api = new CourtSchedulerApi(new ObjectMapper(), request, null, null, null, null, null, null, null, null,
                null, slotsUpdateService, null, new HearingSlotsApiValidator(), null, null, null, null, null, null);
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("courtCentreId", COURT_CENTRE_ID);
        body.put("hearingDate", "2027-01-11");
        body.put("durationInMinutes", 20);
        capture(CourtSchedulerApi.class);

        final ResponseEntity<Map<String, Object>> response = api.postSearchAndBookHearing(HEARING_ID, body);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(2, appender.list.size());
        final String entry = appender.list.get(0).getFormattedMessage();
        final String exit = appender.list.get(1).getFormattedMessage();
        assertFalse(entry.contains("\n"));
        assertFalse(exit.contains("\n"));
        assertTrue(entry.startsWith("POST /hearings/" + HEARING_ID + " ContentType=" + MAGS_SEARCH_AND_BOOK), entry);
        assertEquals(COURT_CENTRE_ID, jsonAfterBodyMarker(entry).get("courtCentreId").asText());
        assertEquals(20, jsonAfterBodyMarker(entry).get("durationInMinutes").asInt());
        assertTrue(exit.startsWith("POST /hearings/" + HEARING_ID + " response: status=200, "), exit);
        assertEquals(HEARING_ID, jsonAfterBodyMarker(exit).get("hearingId").asText());
    }

    @Test
    void generatedRequestObjectIsLoggedAsOneLineOfJson() throws Exception {
        final JudiciaryAvailabilityRuleApiValidator validator = mock(JudiciaryAvailabilityRuleApiValidator.class);
        when(validator.validateAddJudiciaryAvailabilityRule(any())).thenReturn(Json.createObjectBuilder().build());
        final JudiciaryAvailabilityApi api = new JudiciaryAvailabilityApi(
                mock(JudiciaryAvailabilityService.class), null, validator, new ObjectMapper());
        final AddJudiciaryAvailabilityRuleRequest request = new AddJudiciaryAvailabilityRuleRequest().judiciaryId(JUDICIARY_ID);
        capture(JudiciaryAvailabilityApi.class);

        api.addJudiciaryAvailabilityRule(request);

        assertTrue(request.toString().contains("\n"));
        assertEquals(1, appender.list.size());
        final String entry = appender.list.get(0).getFormattedMessage();
        assertFalse(entry.contains("\n"));
        final String marker = "courtscheduler.judiciary.add.availability.rule: ";
        assertTrue(entry.startsWith(marker), entry);
        assertEquals(JUDICIARY_ID, mapper.readTree(entry.substring(marker.length())).get("judiciaryId").asText());
    }

    private void capture(final Class<?> loggingClass) {
        attachedTo = (Logger) LoggerFactory.getLogger(loggingClass);
        appender.start();
        attachedTo.addAppender(appender);
    }

    private JsonNode jsonAfterBodyMarker(final String message) throws Exception {
        return mapper.readTree(message.substring(message.indexOf(BODY_MARKER) + BODY_MARKER.length()));
    }
}
