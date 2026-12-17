package uk.gov.moj.cpp.courtscheduler.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import uk.gov.moj.cpp.courtscheduler.api.service.ProvisionalBookingService;
import uk.gov.moj.cpp.courtscheduler.controllers.GlobalExceptionHandler;
import uk.gov.moj.cpp.courtscheduler.openapi.model.ProvisionalBookingSlots;
import uk.gov.moj.cpp.courtscheduler.validation.RequestSchemaValidationFilter;

import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.json.Json;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * {@code POST /unconfirmedBooking/bulk} - reserves many bookings, each on its own. 200 with
 * {@code failedBookings} listing only the bookings that failed (empty when all were reserved);
 * 400 in the project's {@code {"error": "..."}} shape for no bookings, a missing or blank
 * bookingId, or a repeated bookingId - and the service is never reached on a 400.
 *
 * <p>Driven through MockMvc with the real {@link RequestSchemaValidationFilter} and
 * {@link GlobalExceptionHandler}, as in production. The nested class drops the filter to prove
 * the controller does not depend on it to refuse a bad body.
 */
// Deliberate: MockMvc andExpect(...) performs the assertions, which PMD does not recognise
@SuppressWarnings("PMD.UnitTestShouldIncludeAssert")
class CreateBulkProvisionalBookingsApiTest {

    private static final String PATH = "/unconfirmedBooking/bulk";
    private static final String BULK_MT = "application/vnd.courtscheduler.create.bulk.unconfirmed.bookings+json";
    private static final String USER_ID_HEADER = "CJSCPPUID";
    private static final String USER_ID = "11111111-1111-1111-1111-111111111111";
    private static final String SLOTS = "\"provisionalSlots\":[{\"courtScheduleId\":\"cs-1\",\"hearingStartTime\":\"2026-10-14T10:00:00.000Z\",\"duration\":60}]";
    private static final String BOOKING_1 = "bk-1";
    private static final String BOOKING_2 = "bk-2";
    private static final String CLOSE_BOOKINGS = "}]}";

    private final ProvisionalBookingService provisionalBookingService = mock(ProvisionalBookingService.class);

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(api())
            .setControllerAdvice(new GlobalExceptionHandler())
            .addFilters(new RequestSchemaValidationFilter(new ObjectMapper()))
            .build();

    @Test
    @SuppressWarnings("unchecked")
    void allReserved_isOk_withAnEmptyFailedBookings() throws Exception {
        when(provisionalBookingService.bookProvisionalSlotsInBulk(anyList()))
                .thenReturn(Json.createObjectBuilder().add("failedBookings", Json.createArrayBuilder()).build());

        bulk(mvc, body(BOOKING_1, BOOKING_2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.failedBookings", hasSize(0)));

        final ArgumentCaptor<List<ProvisionalBookingSlots>> captor = ArgumentCaptor.forClass(List.class);
        verify(provisionalBookingService).bookProvisionalSlotsInBulk(captor.capture());
        org.hamcrest.MatcherAssert.assertThat(
                captor.getValue().stream().map(ProvisionalBookingSlots::getBookingId).toList(),
                org.hamcrest.Matchers.is(List.of(BOOKING_1, BOOKING_2)));
    }

    @Test
    void someFailed_isStillOk_listingEachFailureWithItsReason() throws Exception {
        when(provisionalBookingService.bookProvisionalSlotsInBulk(anyList()))
                .thenReturn(Json.createObjectBuilder().add("failedBookings", Json.createArrayBuilder()
                        .add(Json.createObjectBuilder().add("bookingId", BOOKING_2).add("error", "no capacity"))).build());

        bulk(mvc, body(BOOKING_1, BOOKING_2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.failedBookings", hasSize(1)))
                .andExpect(jsonPath("$.failedBookings[0].bookingId").value(BOOKING_2))
                .andExpect(jsonPath("$.failedBookings[0].error").value("no capacity"));
    }

    @Test
    void duplicateBookingIds_areRejectedWith400_namingThem() throws Exception {
        bulk(mvc, body(BOOKING_1, BOOKING_2, BOOKING_1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("duplicated: bk-1")));

        verify(provisionalBookingService, never()).bookProvisionalSlotsInBulk(any());
    }

    @Test
    void emptyBookings_isRejectedWith400() throws Exception {
        assertRejectedBySchema("{\"bookings\":[]}");
    }

    @Test
    void missingBookings_isRejectedWith400() throws Exception {
        assertRejectedBySchema("{}");
    }

    @Test
    void missingBookingId_isRejectedWith400() throws Exception {
        assertRejectedBySchema("{\"bookings\":[{" + SLOTS + CLOSE_BOOKINGS);
    }

    @Test
    void blankBookingId_isRejectedWith400() throws Exception {
        assertRejectedBySchema("{\"bookings\":[{\"bookingId\":\"  \"," + SLOTS + CLOSE_BOOKINGS);
    }

    /**
     * The schema filter skips a media type whose schema it cannot load. The controller must refuse
     * a bad body on its own in that case.
     */
    /* package */ @Nested
    class WithoutTheSchemaFilter {

        private final MockMvc bareMvc = MockMvcBuilders.standaloneSetup(api())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        @Test
        void emptyBookings_isRejectedWith400() throws Exception {
            assertRejected(bareMvc, "{\"bookings\":[]}");
        }

        @Test
        void missingBookingId_isRejectedWith400() throws Exception {
            assertRejected(bareMvc, "{\"bookings\":[{" + SLOTS + CLOSE_BOOKINGS);
        }

        @Test
        void blankBookingId_isRejectedWith400() throws Exception {
            assertRejected(bareMvc, "{\"bookings\":[{\"bookingId\":\"  \"," + SLOTS + CLOSE_BOOKINGS);
        }

        @Test
        void nullBooking_isRejectedWith400() throws Exception {
            assertRejected(bareMvc, "{\"bookings\":[null]}");
        }
    }

    private void assertRejectedBySchema(final String body) throws Exception {
        bulk(mvc, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(startsWith("#")));

        verify(provisionalBookingService, never()).bookProvisionalSlotsInBulk(any());
    }

    private void assertRejected(final MockMvc target, final String body) throws Exception {
        bulk(target, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        verify(provisionalBookingService, never()).bookProvisionalSlotsInBulk(any());
    }

    private static String body(final String... bookingIds) {
        final StringBuilder bookings = new StringBuilder(bookingIds.length * (SLOTS.length() + 32));
        for (final String bookingId : bookingIds) {
            if (!bookings.isEmpty()) {
                bookings.append(',');
            }
            bookings.append("{\"bookingId\":\"").append(bookingId).append("\",").append(SLOTS).append('}');
        }
        return "{\"bookings\":[" + bookings + "]}";
    }

    private static ResultActions bulk(final MockMvc target, final String body) throws Exception {
        return target.perform(post(PATH)
                .header(USER_ID_HEADER, USER_ID)
                .contentType(BULK_MT)
                .content(body));
    }

    private CourtSchedulerApi api() {
        // 20 args, positional: provisionalBookingService is 18th. Nothing else is reached.
        return new CourtSchedulerApi(new ObjectMapper(), mock(HttpServletRequest.class), null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                provisionalBookingService, null, null);
    }
}
