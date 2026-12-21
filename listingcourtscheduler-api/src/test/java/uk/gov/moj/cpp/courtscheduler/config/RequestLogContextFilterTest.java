package uk.gov.moj.cpp.courtscheduler.config;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import uk.gov.moj.cpp.courtscheduler.validation.RequestSchemaValidationFilter;

class RequestLogContextFilterTest {

    private static final String URI = "/listingcourtscheduler-api/rest/courtscheduler/hearings/h-1";
    private static final String CROWN_SEARCH_AND_BOOK = "application/vnd.courtscheduler.crown.search.and.book+json";
    private static final String CORRELATION = "0b0f1a7e-5d6c-4b53-9a52-0d8a4f6f1c11";
    private static final String CAUSATION = "6c1e9f0a-3f0e-4c0e-8a11-1f2e3d4c5b6a";
    private static final String REQUEST = "d2b1c0af-9e8d-4c7b-a6f5-e4d3c2b1a090";
    private static final String TRACE_ID = "traceId";

    private final RequestLogContextFilter filter = new RequestLogContextFilter();
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger filterLogger = (Logger) LoggerFactory.getLogger(RequestLogContextFilter.class);

    @BeforeEach
    void attachAppender() {
        MDC.clear();
        appender.start();
        filterLogger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        filterLogger.detachAppender(appender);
        MDC.clear();
    }

    @Test
    void idsSentByTheCallerAreOnTheLogContextWhileTheRequestRuns() throws Exception {
        final Map<String, String> seen = new HashMap<>();

        filter.doFilter(requestWithIds(), new MockHttpServletResponse(), (req, res) -> seen.putAll(MDC.getCopyOfContextMap()));

        assertEquals(CORRELATION, seen.get(RequestLogContextFilter.CORRELATION_ID));
        assertEquals(CAUSATION, seen.get(RequestLogContextFilter.CAUSATION_ID));
        assertEquals(REQUEST, seen.get(RequestLogContextFilter.REQUEST_ID));
        assertEquals("courtscheduler.crown.search.and.book", seen.get(RequestLogContextFilter.ACTION));
    }

    @Test
    void ownKeysAreRemovedAfterTheRequestAndOtherKeysStay() throws Exception {
        MDC.put(TRACE_ID, "trace-1");

        filter.doFilter(requestWithIds(), new MockHttpServletResponse(), (req, res) -> { });

        assertNull(MDC.get(RequestLogContextFilter.CORRELATION_ID));
        assertNull(MDC.get(RequestLogContextFilter.CAUSATION_ID));
        assertNull(MDC.get(RequestLogContextFilter.REQUEST_ID));
        assertNull(MDC.get(RequestLogContextFilter.ACTION));
        assertEquals("trace-1", MDC.get(TRACE_ID));
    }

    @Test
    void requestWithoutIdsAddsNoIdKeys() throws Exception {
        final Map<String, String> seen = new HashMap<>();

        filter.doFilter(request(), new MockHttpServletResponse(), (req, res) -> seen.putAll(MDC.getCopyOfContextMap()));

        assertFalse(seen.containsKey(RequestLogContextFilter.CORRELATION_ID));
        assertFalse(seen.containsKey(RequestLogContextFilter.CAUSATION_ID));
        assertFalse(seen.containsKey(RequestLogContextFilter.REQUEST_ID));
    }

    @Test
    void exitLineGivesActionStatusAndIds() throws Exception {
        filter.doFilter(requestWithIds(), new MockHttpServletResponse(),
                (req, res) -> ((HttpServletResponse) res).setStatus(422));

        assertEquals(1, appender.list.size());
        final ILoggingEvent exit = appender.list.get(0);
        final String message = exit.getFormattedMessage();
        assertTrue(message.startsWith("POST " + URI + " action=courtscheduler.crown.search.and.book status=422 durationMs="), message);
        assertTrue(message.endsWith("correlationId=" + CORRELATION + " causationId=" + CAUSATION + " requestId=" + REQUEST), message);
        assertEquals(CORRELATION, exit.getMDCPropertyMap().get(RequestLogContextFilter.CORRELATION_ID));
    }

    @Test
    void exitLineShowsADashForAnIdThatWasNotSent() throws Exception {
        filter.doFilter(request(), new MockHttpServletResponse(), (req, res) -> { });

        final String message = appender.list.get(0).getFormattedMessage();
        assertTrue(message.endsWith("status=200 durationMs=" + durationOf(message) + " correlationId=- causationId=- requestId=-"), message);
    }

    @Test
    void failureFurtherDownIsRethrownLoggedAndCleanedUp() {
        final FilterChain failing = (req, res) -> {
            throw new ServletException("boom");
        };

        assertThrows(ServletException.class,
                () -> filter.doFilter(requestWithIds(), new MockHttpServletResponse(), failing));

        assertTrue(appender.list.get(0).getFormattedMessage().contains(" status=none "));
        assertNull(MDC.get(RequestLogContextFilter.CORRELATION_ID));
    }

    @Test
    void lineBreaksAndOtherUnsafeCharactersInAnIdAreReplaced() throws Exception {
        final MockHttpServletRequest request = request();
        request.addHeader(RequestLogContextFilter.CORRELATION_HEADER, "abc\r\nINFO forged \"line\"");
        final Map<String, String> seen = new HashMap<>();

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> seen.putAll(MDC.getCopyOfContextMap()));

        assertEquals("abc__INFO forged _line_", seen.get(RequestLogContextFilter.CORRELATION_ID));
    }

    @Test
    void overlongIdIsCut() {
        final String cleaned = RequestLogContextFilter.clean("a".repeat(RequestLogContextFilter.MAX_VALUE_LENGTH + 20));

        assertEquals(RequestLogContextFilter.MAX_VALUE_LENGTH, cleaned.length());
    }

    @Test
    void requestBodyIsLeftUnreadForTheRestOfTheChain() throws Exception {
        final byte[] body = "{\"courtCentreId\":\"c-1\"}".getBytes(StandardCharsets.UTF_8);
        final MockHttpServletRequest request = request();
        request.setContent(body);
        final byte[][] readDownstream = new byte[1][];

        filter.doFilter(request, new MockHttpServletResponse(),
                (req, res) -> readDownstream[0] = req.getInputStream().readAllBytes());

        assertArrayEquals(body, readDownstream[0]);
    }

    @Test
    void responseGetsNoNewHeader() throws Exception {
        final MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(requestWithIds(), response, (req, res) -> { });

        assertTrue(response.getHeaderNames().isEmpty());
    }

    @Test
    void actuatorRequestsAreNotLogged() throws Exception {
        final MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/listingcourtscheduler-api/rest/courtscheduler/actuator/health");
        request.addHeader(RequestLogContextFilter.CORRELATION_HEADER, CORRELATION);
        final Map<String, String> seen = new HashMap<>();

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            if (MDC.getCopyOfContextMap() != null) {
                seen.putAll(MDC.getCopyOfContextMap());
            }
        });

        assertTrue(seen.isEmpty());
        assertTrue(appender.list.isEmpty());
    }

    @Test
    void runsBeforeAuthorisationAndSchemaValidation() {
        final int order = RequestLogContextFilter.class.getAnnotation(Order.class).value();
        final int authorisationOrder = Ordered.HIGHEST_PRECEDENCE + 30;
        final int schemaValidationOrder = RequestSchemaValidationFilter.class.getAnnotation(Order.class).value();

        assertTrue(order < authorisationOrder);
        assertTrue(order < schemaValidationOrder);
    }

    private static String durationOf(final String message) {
        final String marker = "durationMs=";
        final int start = message.indexOf(marker) + marker.length();
        return message.substring(start, message.indexOf(' ', start));
    }

    private static MockHttpServletRequest request() {
        final MockHttpServletRequest request = new MockHttpServletRequest("POST", URI);
        request.setContentType(CROWN_SEARCH_AND_BOOK);
        return request;
    }

    private static MockHttpServletRequest requestWithIds() {
        final MockHttpServletRequest request = request();
        request.addHeader(RequestLogContextFilter.CORRELATION_HEADER, CORRELATION);
        request.addHeader(RequestLogContextFilter.CAUSATION_HEADER, CAUSATION);
        request.addHeader(RequestLogContextFilter.REQUEST_ID_HEADER, REQUEST);
        return request;
    }
}
