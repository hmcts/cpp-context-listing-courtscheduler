package uk.gov.moj.cpp.courtscheduler.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import uk.gov.moj.cpp.courtscheduler.api.service.JudiciaryAvailabilityService;
import uk.gov.moj.cpp.courtscheduler.api.service.SearchAvailableJudiciariesService;
import uk.gov.moj.cpp.courtscheduler.api.service.rota.helper.ChangeJudiciaryForHearingsHelper;
import uk.gov.moj.cpp.courtscheduler.api.validator.JudiciaryAvailabilityRuleApiValidator;
import uk.gov.moj.cpp.courtscheduler.openapi.model.DeleteJudiciaryAvailabilityRuleRequest;
import uk.gov.moj.cpp.courtscheduler.openapi.model.UpdateJudiciaryAvailabilityRuleRequest;

/**
 * Unit tests for the sync-to-listing behaviour added to {@link JudiciaryAvailabilityApi}
 * for update and delete availability-rule endpoints (Scenarios 1-3 in SPRDT-xxxx).
 *
 * <p>See {@link RotaFileProcessorApiTest} for the rewrite-pattern used here.</p>
 */
@ExtendWith(MockitoExtension.class)
class JudiciaryAvailabilityApiTest {

    private static final JsonObject EMPTY_ERRORS = Json.createObjectBuilder().build();

    @Mock
    private JudiciaryAvailabilityService judiciaryAvailabilityService;

    @Mock
    private SearchAvailableJudiciariesService searchAvailableJudiciariesService;

    @Mock
    private JudiciaryAvailabilityRuleApiValidator validator;

    @Mock
    private ObjectMapper objectMapper;

    @Mock
    private ChangeJudiciaryForHearingsHelper changeJudiciaryForHearingsHelper;

    @InjectMocks
    private JudiciaryAvailabilityApi api;

    // ----- updateJudiciaryAvailabilityRule -----

    @Test
    void shouldCallSyncHelperWhenUpdateReturnsAffectedCourtScheduleIds() {
        final UpdateJudiciaryAvailabilityRuleRequest request = new UpdateJudiciaryAvailabilityRuleRequest();
        final List<String> affectedIds = List.of("cs-1", "cs-2");
        final List<JsonObject> payloads = List.of(Json.createObjectBuilder().add("hearingId", "h-1").build());

        when(validator.validateUpdateJudiciaryAvailabilityRule(request)).thenReturn(EMPTY_ERRORS);
        when(judiciaryAvailabilityService.updateJudiciaryAvailabilityRule(request)).thenReturn(affectedIds);
        when(changeJudiciaryForHearingsHelper.createChangeJudiciaryForHearingsPayloads(affectedIds)).thenReturn(payloads);

        final ResponseEntity<Void> response = api.updateJudiciaryAvailabilityRule(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(changeJudiciaryForHearingsHelper).createChangeJudiciaryForHearingsPayloads(eq(affectedIds));
        verify(changeJudiciaryForHearingsHelper).sendChangeJudiciaryForHearingsCommands(eq(payloads));
    }

    @Test
    void shouldNotCallSyncHelperWhenUpdateReturnsNoAffectedIds() {
        final UpdateJudiciaryAvailabilityRuleRequest request = new UpdateJudiciaryAvailabilityRuleRequest();

        when(validator.validateUpdateJudiciaryAvailabilityRule(request)).thenReturn(EMPTY_ERRORS);
        when(judiciaryAvailabilityService.updateJudiciaryAvailabilityRule(request)).thenReturn(Collections.emptyList());

        final ResponseEntity<Void> response = api.updateJudiciaryAvailabilityRule(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(changeJudiciaryForHearingsHelper, never()).createChangeJudiciaryForHearingsPayloads(any());
        verify(changeJudiciaryForHearingsHelper, never()).sendChangeJudiciaryForHearingsCommands(any());
    }

    @Test
    void shouldSwallowRuntimeExceptionFromSyncHelperOnUpdate() {
        final UpdateJudiciaryAvailabilityRuleRequest request = new UpdateJudiciaryAvailabilityRuleRequest();

        when(validator.validateUpdateJudiciaryAvailabilityRule(request)).thenReturn(EMPTY_ERRORS);
        when(judiciaryAvailabilityService.updateJudiciaryAvailabilityRule(request)).thenReturn(List.of("cs-1"));
        when(changeJudiciaryForHearingsHelper.createChangeJudiciaryForHearingsPayloads(any()))
                .thenThrow(new RuntimeException("downstream unavailable"));

        final ResponseEntity<Void> response = api.updateJudiciaryAvailabilityRule(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    // ----- deleteJudiciaryAvailabilityRule -----

    @Test
    void shouldCallSyncHelperWhenDeleteReturnsAffectedCourtScheduleIds() {
        final DeleteJudiciaryAvailabilityRuleRequest request = new DeleteJudiciaryAvailabilityRuleRequest();
        final List<String> affectedIds = List.of("cs-3");
        final List<JsonObject> payloads = List.of(Json.createObjectBuilder().add("hearingId", "h-2").build());

        when(validator.validateDeleteJudiciaryAvailabilityRule(request)).thenReturn(EMPTY_ERRORS);
        when(judiciaryAvailabilityService.deleteJudiciaryAvailabilityRule(request)).thenReturn(affectedIds);
        when(changeJudiciaryForHearingsHelper.createChangeJudiciaryForHearingsPayloads(affectedIds)).thenReturn(payloads);

        final ResponseEntity<Void> response = api.deleteJudiciaryAvailabilityRule(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(changeJudiciaryForHearingsHelper).createChangeJudiciaryForHearingsPayloads(eq(affectedIds));
        verify(changeJudiciaryForHearingsHelper).sendChangeJudiciaryForHearingsCommands(eq(payloads));
    }

    @Test
    void shouldNotCallSyncHelperWhenDeleteReturnsNoAffectedIds() {
        final DeleteJudiciaryAvailabilityRuleRequest request = new DeleteJudiciaryAvailabilityRuleRequest();

        when(validator.validateDeleteJudiciaryAvailabilityRule(request)).thenReturn(EMPTY_ERRORS);
        when(judiciaryAvailabilityService.deleteJudiciaryAvailabilityRule(request)).thenReturn(Collections.emptyList());

        final ResponseEntity<Void> response = api.deleteJudiciaryAvailabilityRule(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(changeJudiciaryForHearingsHelper, never()).createChangeJudiciaryForHearingsPayloads(any());
        verify(changeJudiciaryForHearingsHelper, never()).sendChangeJudiciaryForHearingsCommands(any());
    }

    @Test
    void shouldSwallowRuntimeExceptionFromSyncHelperOnDelete() {
        final DeleteJudiciaryAvailabilityRuleRequest request = new DeleteJudiciaryAvailabilityRuleRequest();

        when(validator.validateDeleteJudiciaryAvailabilityRule(request)).thenReturn(EMPTY_ERRORS);
        when(judiciaryAvailabilityService.deleteJudiciaryAvailabilityRule(request)).thenReturn(List.of("cs-1"));
        when(changeJudiciaryForHearingsHelper.createChangeJudiciaryForHearingsPayloads(any()))
                .thenThrow(new RuntimeException("downstream unavailable"));

        final ResponseEntity<Void> response = api.deleteJudiciaryAvailabilityRule(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
    }
}
