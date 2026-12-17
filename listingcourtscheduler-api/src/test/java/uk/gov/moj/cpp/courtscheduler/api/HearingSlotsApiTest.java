package uk.gov.moj.cpp.courtscheduler.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import uk.gov.moj.cpp.courtscheduler.api.converter.AllocatedSlotConverter;
import uk.gov.moj.cpp.courtscheduler.api.converter.HearingSlotRequestParamConverter;
import uk.gov.moj.cpp.courtscheduler.api.service.SlotsSearchService;
import uk.gov.moj.cpp.courtscheduler.api.service.SlotsUpdateService;
import uk.gov.moj.cpp.courtscheduler.api.validator.HearingSlotsApiValidator;
import uk.gov.moj.cpp.courtscheduler.api.validator.ValidationException;
import uk.gov.moj.cpp.courtscheduler.common.service.AllocatedListingService;
import uk.gov.moj.cpp.courtscheduler.domain.HearingSlotRequestParam;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.json.JsonValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * LPT-2770: GET /hearingslots picks the search method from minAvailableSlots. With the parameter
 * the controller must call {@code searchWithMinAvailableSlots} on the injected bean, so the
 * REPEATABLE READ annotation applies; without it, {@code search} exactly as before.
 */
class HearingSlotsApiTest {

    private static final String GET_HEARING_SLOTS_ACCEPT = "application/vnd.courtscheduler.get.hearing.slots+json";
    private static final String GET_HEARING_IDS_ACCEPT = "application/vnd.courtscheduler.get.hearing.ids+json";
    private static final int MIN_AVAILABLE_SLOTS = 25;

    private final SlotsSearchService slotsSearchService = mock(SlotsSearchService.class);
    private final AllocatedListingService allocatedListingService = mock(AllocatedListingService.class);
    private final HearingSlotsApiValidator validator = mock(HearingSlotsApiValidator.class);

    private final HearingSlotsApi api = new HearingSlotsApi(mock(SlotsUpdateService.class), slotsSearchService,
            allocatedListingService, validator, mock(AllocatedSlotConverter.class),
            new HearingSlotRequestParamConverter(), new ObjectMapper());

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void shouldUseTheRepeatableReadSearchWhenMinAvailableSlotsIsSent() {
        givenAccept(GET_HEARING_SLOTS_ACCEPT);
        when(slotsSearchService.searchWithMinAvailableSlots(any())).thenReturn(JsonValue.EMPTY_JSON_OBJECT);

        callGetHearingSlots(MIN_AVAILABLE_SLOTS);

        final ArgumentCaptor<HearingSlotRequestParam> param = ArgumentCaptor.forClass(HearingSlotRequestParam.class);
        verify(slotsSearchService).searchWithMinAvailableSlots(param.capture());
        verify(slotsSearchService, never()).search(any());
        assertEquals(MIN_AVAILABLE_SLOTS, param.getValue().minAvailableSlots());
    }

    @Test
    void shouldUseThePlainSearchWithoutMinAvailableSlots() {
        givenAccept(GET_HEARING_SLOTS_ACCEPT);
        when(slotsSearchService.search(any())).thenReturn(JsonValue.EMPTY_JSON_OBJECT);

        callGetHearingSlots(null);

        final ArgumentCaptor<HearingSlotRequestParam> param = ArgumentCaptor.forClass(HearingSlotRequestParam.class);
        verify(slotsSearchService).search(param.capture());
        verify(slotsSearchService, never()).searchWithMinAvailableSlots(any());
        assertNull(param.getValue().minAvailableSlots());
    }

    @Test
    void shouldUseNeitherSearchForTheHearingIdsAccept() {
        givenAccept(GET_HEARING_IDS_ACCEPT);
        when(allocatedListingService.getHearingIds(any())).thenReturn(JsonValue.EMPTY_JSON_OBJECT);

        callGetHearingSlots(MIN_AVAILABLE_SLOTS);

        verify(allocatedListingService).getHearingIds(any());
        verifyNoInteractions(slotsSearchService);
    }

    // LPT-2770: Spring binds "2 5" as 25 and "0x19" as 25, so the raw query value is checked first
    @ParameterizedTest(name = "raw minAvailableSlots \"{0}\" is rejected")
    @ValueSource(strings = {"2 5", "0x19", "+25", "2147483648"})
    void shouldRejectARawMinAvailableSlotsThatIsNotPlainDecimal(final String raw) {
        givenAcceptAndMinAvailableSlots(GET_HEARING_SLOTS_ACCEPT, raw);

        final ValidationException thrown = assertThrows(ValidationException.class,
                () -> callGetHearingSlots(MIN_AVAILABLE_SLOTS));

        assertEquals("minAvailableSlots must be a whole number", thrown.getErrors().getString("errorMessage"));
        verifyNoInteractions(slotsSearchService, validator);
    }

    // LPT-2770: plain decimal, a negative (left to the validator) and blank (treated as not sent) pass the raw check
    @ParameterizedTest(name = "raw minAvailableSlots \"{0}\" passes the raw check")
    @ValueSource(strings = {"25", "-1", " "})
    void shouldAcceptARawMinAvailableSlotsThatIsPlainDecimalOrBlank(final String raw) {
        givenAcceptAndMinAvailableSlots(GET_HEARING_SLOTS_ACCEPT, raw);
        when(slotsSearchService.searchWithMinAvailableSlots(any())).thenReturn(JsonValue.EMPTY_JSON_OBJECT);

        callGetHearingSlots(MIN_AVAILABLE_SLOTS);

        verify(validator).getHearingSlotsValidation(any());
    }

    // LPT-2770: named as an action, not a getter (PMD LinguisticNaming)
    private void callGetHearingSlots(final Integer minAvailableSlots) {
        when(validator.getHearingSlotsValidation(any())).thenReturn(JsonValue.EMPTY_JSON_OBJECT);
        api.getHearingSlots("ADULT", "2027-01-11", "2027-01-11", "10", "1", "MAGISTRATES", null, null,
                "B01LY00", null, null, null, null, "true", null, null, null, "FINAL", minAvailableSlots);
    }

    private static void givenAccept(final String accept) {
        givenAcceptAndMinAvailableSlots(accept, null);
    }

    private static void givenAcceptAndMinAvailableSlots(final String accept, final String rawMinAvailableSlots) {
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/hearingslots");
        request.addHeader("Accept", accept);
        if (rawMinAvailableSlots != null) {
            request.setParameter("minAvailableSlots", rawMinAvailableSlots);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
}
