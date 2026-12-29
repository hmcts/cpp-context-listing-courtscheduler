package uk.gov.moj.cpp.courtscheduler.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * CRA-469: a minAvailableSlots that Spring cannot bind to an Integer gets the same 400 message as the
 * values HearingSlotsApi rejects itself, not Spring's conversion text naming Java types. Other
 * parameters keep Spring's message.
 */
class MinAvailableSlotsBindingErrorTest {

    private static final String WHOLE_NUMBER_MESSAGE = "minAvailableSlots must be a whole number";
    private static final String OTHER_NUMBER = "otherNumber";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new BindingEndpoint())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @ParameterizedTest(name = "minAvailableSlots={0} gives the whole-number message")
    @ValueSource(strings = {"abc", "2.5", "99999999999"})
    void unbindableMinAvailableSlotsGetsTheWholeNumberMessage(final String value) throws Exception {
        final MockHttpServletResponse response = mvc.perform(get("/bind").param("minAvailableSlots", value))
                .andReturn().getResponse();

        assertEquals(HttpStatus.BAD_REQUEST.value(), response.getStatus());
        assertEquals(WHOLE_NUMBER_MESSAGE, errorOf(response));
    }

    @Test
    void anotherUnbindableParameterKeepsSpringsMessage() throws Exception {
        final MockHttpServletResponse response = mvc.perform(get("/bind").param(OTHER_NUMBER, "abc"))
                .andReturn().getResponse();

        assertEquals(HttpStatus.BAD_REQUEST.value(), response.getStatus());
        final String error = errorOf(response);
        assertTrue(error.contains(OTHER_NUMBER), error);
        assertNotEquals(WHOLE_NUMBER_MESSAGE, error);
    }

    private String errorOf(final MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString()).get("error").asText();
    }

    @RestController
    /* default */ static class BindingEndpoint {
        @GetMapping("/bind")
        /* default */ String bind(@RequestParam(name = "minAvailableSlots", required = false) final Integer minAvailableSlots,
                                  @RequestParam(name = OTHER_NUMBER, required = false) final Integer otherNumber) {
            return "ok";
        }
    }
}
