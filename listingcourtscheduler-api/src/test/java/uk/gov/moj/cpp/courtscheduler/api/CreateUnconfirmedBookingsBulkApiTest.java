package uk.gov.moj.cpp.courtscheduler.api;

import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.util.ReflectionTestUtils.setField;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import uk.gov.moj.cpp.courtscheduler.api.service.BulkReservationOutcome;
import uk.gov.moj.cpp.courtscheduler.api.service.ProvisionalBookingService;
import uk.gov.moj.cpp.courtscheduler.controllers.GlobalExceptionHandler;
import uk.gov.moj.cpp.courtscheduler.envelope.EnvelopeResponseBodyAdvice;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtschedulerCreateUnconfirmedBookingsBulk;
import uk.gov.moj.cpp.courtscheduler.validation.RequestSchemaValidationFilter;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * LPT-2770 Part A: {@code POST /unconfirmedBookings/bulk} on the wire. Driven through MockMvc with
 * the real {@link RequestSchemaValidationFilter}, {@link GlobalExceptionHandler},
 * {@link BulkBookingRequestBodyAdvice} and {@link EnvelopeResponseBodyAdvice}, so the tests see what
 * the running app sends. The nested class drops the filter to prove the request-body advice and
 * the controller refuse a bad body on their own. The service is mocked: what it decides is covered
 * by ReservationServiceTest.
 */
// Deliberate: MockMvc andExpect(...) performs the assertions, which PMD does not recognise
@SuppressWarnings("PMD.UnitTestShouldIncludeAssert")
class CreateUnconfirmedBookingsBulkApiTest {

    private static final String PATH = "/unconfirmedBookings/bulk";
    private static final String BULK_MT = "application/vnd.courtscheduler.create.unconfirmed.bookings.bulk+json";
    private static final String BULK_RESPONSE_MT = "application/vnd.courtscheduler.create.unconfirmed.bookings.bulk.response+json";
    private static final String USER_ID_HEADER = "CJSCPPUID";
    private static final String USER_ID = "11111111-1111-1111-1111-111111111111";
    private static final String ID_1 = "0b6f2f0e-6c1e-4a53-9a51-2f1f7c3c9d10";
    private static final String ID_2 = "5a8d3c2b-1e4f-4b6a-8c7d-9e0f1a2b3c4d";
    private static final String VALID = """
            {"requestId":"7d0f6a52-3b8e-4a8e-9a57-0d3c1f6b2e11","courtScheduleId":"3f1c2b9e-5a6d-4e7f-8a9b-0c1d2e3f4a5b",\
            "hearingStartTime":"2026-12-22T10:00:00.000Z","duration":20,"numberOfSlots":2}""";
    private static final String ERROR = "$.error";
    private static final String BOOKING_IDS = "$.bookingIds";
    // LPT-2770: shared path of the first booking id
    private static final String FIRST_BOOKING_ID = BOOKING_IDS + "[0]";
    private static final String OVER_100 = "x".repeat(101);
    private static final String REQUEST_ID_FIELD = "\"requestId\":\"r-1\",";
    private static final String COURT_SCHEDULE_ID_FIELD = "\"courtScheduleId\":\"cs-1\",";
    private static final String START_FIELD = "\"hearingStartTime\":\"2026-12-22T10:00:00.000Z\",";
    private static final String NUMBER_OF_SLOTS_1 = "\"numberOfSlots\":1";

    /** Every body the schema refuses; without the filter the advice or the controller must refuse it too. */
    private static final List<String> BAD_BODIES = List.of(
            body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD.replace(",", "")),
            body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"numberOfSlots\":null"),
            body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"numberOfSlots\":0"),
            body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"numberOfSlots\":-1"),
            body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"numberOfSlots\":101"),
            body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"numberOfSlots\":\"x\""),
            body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"numberOfSlots\":1.5"),
            body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"duration\":1.5,\"numberOfSlots\":1"),
            body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"duration\":\"x\",\"numberOfSlots\":1"),
            body(COURT_SCHEDULE_ID_FIELD + START_FIELD + NUMBER_OF_SLOTS_1),
            body("\"requestId\":\"   \"," + COURT_SCHEDULE_ID_FIELD + START_FIELD + NUMBER_OF_SLOTS_1),
            body("\"requestId\":\"" + OVER_100 + "\"," + COURT_SCHEDULE_ID_FIELD + START_FIELD + NUMBER_OF_SLOTS_1),
            body(REQUEST_ID_FIELD + START_FIELD + NUMBER_OF_SLOTS_1),
            body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + NUMBER_OF_SLOTS_1));

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ProvisionalBookingService provisionalBookingService = mock(ProvisionalBookingService.class);

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(api())
            .setControllerAdvice(advices())
            .addFilters(new RequestSchemaValidationFilter(new ObjectMapper()))
            .build();

    // A1
    @Test
    void validBody_answers200WithTheBookingIds_withTheVendorAndThePlainJsonAccept() throws Exception {
        givenOutcome(BulkReservationOutcome.granted(List.of(ID_1, ID_2)));

        send(mvc, VALID, BULK_RESPONSE_MT)
                .andExpect(status().isOk())
                .andExpect(jsonPath(FIRST_BOOKING_ID).value(ID_1))
                .andExpect(jsonPath(BOOKING_IDS + "[1]").value(ID_2));
        verify(provisionalBookingService, times(1)).bookUnconfirmedBookingsInBulk(any());

        send(mvc, VALID, MediaType.APPLICATION_JSON_VALUE)
                .andExpect(status().isOk())
                .andExpect(jsonPath(FIRST_BOOKING_ID).value(ID_1));
    }

    // A1: replays are answered exactly like grants
    @Test
    void replayedOutcome_answers200WithTheStoredIds() throws Exception {
        givenOutcome(BulkReservationOutcome.replayed(List.of(ID_2, ID_1)));

        send(mvc, VALID, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath(FIRST_BOOKING_ID).value(ID_2))
                .andExpect(jsonPath(BOOKING_IDS + "[1]").value(ID_1));
    }

    // A2
    @Test
    void theRamlExampleRequest_passesTheRealSchemaFilter() throws Exception {
        givenOutcome(BulkReservationOutcome.granted(List.of(ID_1)));
        final String example = Files.readString(
                Path.of("src/raml/json/courtscheduler.create.unconfirmed.bookings.bulk.json"), StandardCharsets.UTF_8);

        send(mvc, example, null).andExpect(status().isOk());
        verify(provisionalBookingService).bookUnconfirmedBookingsInBulk(any());
    }

    // A3
    @Test
    void everyBadBody_isRefusedByTheSchema_andTheServiceIsNeverCalled() throws Exception {
        for (final String bad : BAD_BODIES) {
            send(mvc, bad, null)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath(ERROR).value(startsWith("#")));
        }
        verify(provisionalBookingService, never()).bookUnconfirmedBookingsInBulk(any());
    }

    // A4
    @Test
    void anUnparseableStartTime_isRefusedByTheController() throws Exception {
        send(mvc, body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + "\"hearingStartTime\":\"not-a-date\",\"numberOfSlots\":1"), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath(ERROR).value("hearingStartTime is not an ISO-8601 date-time with an offset"));
        verify(provisionalBookingService, never()).bookUnconfirmedBookingsInBulk(any());
    }

    // A5
    @Test
    void everyRefusal_answers422WithExactlyItsCode() throws Exception {
        for (final BulkReservationOutcome.Status code : List.of(BulkReservationOutcome.Status.SESSION_FULL,
                BulkReservationOutcome.Status.SESSION_NOT_AVAILABLE, BulkReservationOutcome.Status.SESSION_NOT_SUPPORTED,
                BulkReservationOutcome.Status.REQUEST_ID_REUSED)) {
            givenOutcome(BulkReservationOutcome.refused(code, null));

            send(mvc, VALID, null)
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(content().json("{\"error\":\"" + code.name() + "\"}", true));
        }
    }

    // A6
    @Test
    void anInvalidOutcome_answers400WithItsDetail() throws Exception {
        givenOutcome(BulkReservationOutcome.refused(BulkReservationOutcome.Status.INVALID, "duration is required"));

        send(mvc, VALID, null)
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"duration is required\"}", true));
    }

    // A8
    @Test
    void anyExceptionFromTheService_answers500NotA400() throws Exception {
        for (final RuntimeException fault : List.of(new NullPointerException("npe"), new IllegalArgumentException("iae"),
                new IndexOutOfBoundsException("ioobe"))) {
            reset(provisionalBookingService);
            when(provisionalBookingService.bookUnconfirmedBookingsInBulk(any())).thenThrow(fault);

            send(mvc, VALID, null)
                    .andExpect(status().isInternalServerError())
                    .andExpect(content().json("{\"error\":\"Internal Server Error\"}", true));
        }
    }

    // A9
    @Test
    void aNulCharacterInAnId_isRefused() throws Exception {
        assertNulRefused(mvc);
    }

    // A9
    @Test
    void anExplicitNullDuration_isAcceptedAsAbsent() throws Exception {
        assertExplicitNullDurationAccepted(mvc);
    }

    // A10
    @Test
    void wireShape_isTheSameWhateverTheAccept() throws Exception {
        for (final String accept : new String[] {BULK_RESPONSE_MT, MediaType.APPLICATION_JSON_VALUE, null}) {
            givenOutcome(BulkReservationOutcome.granted(List.of(ID_1)));
            send(mvc, VALID, accept)
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Type", jsonContentType()))
                    .andExpect(jsonPath(FIRST_BOOKING_ID).value(ID_1))
                    .andExpect(jsonPath("$._metadata").isMap())
                    .andExpect(jsonPath("$._metadata.name").value(nullValue()));

            send(mvc, body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"numberOfSlots\":0"), accept)
                    .andExpect(status().isBadRequest())
                    .andExpect(header().string("Content-Type", jsonContentType()))
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath(ERROR).exists());

            givenOutcome(BulkReservationOutcome.refused(BulkReservationOutcome.Status.SESSION_FULL, null));
            send(mvc, VALID, accept)
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(header().string("Content-Type", jsonContentType()))
                    .andExpect(content().json("{\"error\":\"SESSION_FULL\"}", true));
        }
    }

    /** A7 and A9 without the schema filter (it passes a request through when it cannot load the schema). */
    /* package */ @Nested
    class WithoutTheSchemaFilter {

        private final MockMvc bareMvc = MockMvcBuilders.standaloneSetup(api())
                .setControllerAdvice(advices())
                .build();

        @Test
        void validBody_answers200() throws Exception {
            givenOutcome(BulkReservationOutcome.granted(List.of(ID_1)));

            send(bareMvc, VALID, null)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath(FIRST_BOOKING_ID).value(ID_1));
        }

        // A7
        @Test
        void everyBadBody_isStillRefused_andTheServiceIsNeverCalled() throws Exception {
            for (final String bad : BAD_BODIES) {
                send(bareMvc, bad, null)
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath(ERROR).exists());
            }
            verify(provisionalBookingService, never()).bookUnconfirmedBookingsInBulk(any());
        }

        // A7: the fractions are caught by the request-body advice, not read as 1
        @Test
        void fractions_areRefusedByTheRequestBodyAdvice() throws Exception {
            send(bareMvc, body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"numberOfSlots\":1.5"), null)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath(ERROR).value("numberOfSlots must be a whole number"));
            send(bareMvc, body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"duration\":1.5,\"numberOfSlots\":1"), null)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath(ERROR).value("duration must be a whole number"));
            verify(provisionalBookingService, never()).bookUnconfirmedBookingsInBulk(any());
        }

        // A9
        @Test
        void aNulCharacterInAnId_isRefused() throws Exception {
            assertNulRefused(bareMvc);
        }

        // LPT-2770 Part A: binding would turn these into strings ("123", "true"); the advice refuses them
        @Test
        void nonStringIdsAndStartTime_areRefusedByTheRequestBodyAdvice() throws Exception {
            assertRefusedWith(bareMvc, body("\"requestId\":123," + COURT_SCHEDULE_ID_FIELD + START_FIELD + NUMBER_OF_SLOTS_1),
                    "requestId must be a string");
            assertRefusedWith(bareMvc, body(REQUEST_ID_FIELD + "\"courtScheduleId\":true," + START_FIELD + NUMBER_OF_SLOTS_1),
                    "courtScheduleId must be a string");
            assertRefusedWith(bareMvc, body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + "\"hearingStartTime\":20261222,"
                    + NUMBER_OF_SLOTS_1), "hearingStartTime must be a string");
            assertRefusedWith(bareMvc, body("\"requestId\":{\"a\":1}," + COURT_SCHEDULE_ID_FIELD + START_FIELD + NUMBER_OF_SLOTS_1),
                    "requestId must be a string");
            assertRefusedWith(bareMvc, body(REQUEST_ID_FIELD + "\"courtScheduleId\":[\"cs\"]," + START_FIELD + NUMBER_OF_SLOTS_1),
                    "courtScheduleId must be a string");
        }

        /*
         * A7: which layer answers without the filter. Missing fields, over-length ids and the
         * numberOfSlots range are refused by bean validation on the generated model (@NotNull,
         * @Size, @Min, @Max) before the controller runs; a whitespace-only id passes @Size(min = 1)
         * and is refused by the controller's own check.
         */
        @Test
        void eachRuleIsRefusedWithItsLayersMessage() throws Exception {
            assertRefusedWith(bareMvc, body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD.replace(",", "")),
                    "must not be null");
            assertRefusedWith(bareMvc, body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"numberOfSlots\":0"),
                    "must be greater than or equal to 1");
            assertRefusedWith(bareMvc, body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"numberOfSlots\":101"),
                    "must be less than or equal to 100");
            assertRefusedWith(bareMvc, body(COURT_SCHEDULE_ID_FIELD + START_FIELD + NUMBER_OF_SLOTS_1), "must not be null");
            assertRefusedWith(bareMvc, body("\"requestId\":\"" + OVER_100 + "\"," + COURT_SCHEDULE_ID_FIELD + START_FIELD
                    + NUMBER_OF_SLOTS_1), "size must be between 1 and 100");
            assertRefusedWith(bareMvc, body("\"requestId\":\"   \"," + COURT_SCHEDULE_ID_FIELD + START_FIELD + NUMBER_OF_SLOTS_1),
                    "requestId must be non-blank and at most 100 characters");
            assertRefusedWith(bareMvc, body(REQUEST_ID_FIELD + "\"courtScheduleId\":\"  \"," + START_FIELD + NUMBER_OF_SLOTS_1),
                    "courtScheduleId must be non-blank and at most 100 characters");
            assertRefusedWith(bareMvc, body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + "\"hearingStartTime\":\"  \","
                    + NUMBER_OF_SLOTS_1), "hearingStartTime is required");
        }

        // A9
        @Test
        void anExplicitNullDuration_isAcceptedAsAbsent() throws Exception {
            assertExplicitNullDurationAccepted(bareMvc);
        }
    }

    private void assertRefusedWith(final MockMvc target, final String body, final String error) throws Exception {
        send(target, body, null)
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"" + error + "\"}", true));
        verify(provisionalBookingService, never()).bookUnconfirmedBookingsInBulk(any());
    }

    private void assertNulRefused(final MockMvc target) throws Exception {
        send(target, body("\"requestId\":\"r\\u0000x\"," + COURT_SCHEDULE_ID_FIELD + START_FIELD + NUMBER_OF_SLOTS_1), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath(ERROR).value(containsString("NUL")));
        send(target, body(REQUEST_ID_FIELD + "\"courtScheduleId\":\"cs\\u0000\"," + START_FIELD + NUMBER_OF_SLOTS_1), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath(ERROR).value(containsString("NUL")));
        verify(provisionalBookingService, never()).bookUnconfirmedBookingsInBulk(any());
    }

    private void assertExplicitNullDurationAccepted(final MockMvc target) throws Exception {
        givenOutcome(BulkReservationOutcome.granted(List.of(ID_1)));

        send(target, body(REQUEST_ID_FIELD + COURT_SCHEDULE_ID_FIELD + START_FIELD + "\"duration\":null,\"numberOfSlots\":1"), null)
                .andExpect(status().isOk());

        final ArgumentCaptor<CourtschedulerCreateUnconfirmedBookingsBulk> sent =
                ArgumentCaptor.forClass(CourtschedulerCreateUnconfirmedBookingsBulk.class);
        verify(provisionalBookingService).bookUnconfirmedBookingsInBulk(sent.capture());
        assertThat(sent.getValue().getDuration(), is(nullValue()));
        assertThat(sent.getValue().getNumberOfSlots(), is(1));
    }

    private void givenOutcome(final BulkReservationOutcome outcome) {
        reset(provisionalBookingService);
        when(provisionalBookingService.bookUnconfirmedBookingsInBulk(any())).thenReturn(outcome);
    }

    private static org.hamcrest.Matcher<String> jsonContentType() {
        return anyOf(startsWith(MediaType.APPLICATION_JSON_VALUE), containsString("+json"), endsWith("json"));
    }

    private static String body(final String fields) {
        return "{" + fields + "}";
    }

    private static ResultActions send(final MockMvc target, final String body, final String accept) throws Exception {
        final MockHttpServletRequestBuilder request = post(PATH)
                .header(USER_ID_HEADER, USER_ID)
                .contentType(BULK_MT)
                .content(body);
        if (accept != null) {
            request.accept(accept);
        }
        return target.perform(request);
    }

    private Object[] advices() {
        final EnvelopeResponseBodyAdvice envelope = new EnvelopeResponseBodyAdvice(objectMapper);
        setField(envelope, "envelopeEnabled", true);
        return new Object[] {new GlobalExceptionHandler(), new BulkBookingRequestBodyAdvice(objectMapper), envelope};
    }

    private CourtSchedulerApi api() {
        // 20 args, positional: provisionalBookingService is 18th. Nothing else is reached.
        return new CourtSchedulerApi(new ObjectMapper(), mock(HttpServletRequest.class), null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                provisionalBookingService, null, null);
    }
}
