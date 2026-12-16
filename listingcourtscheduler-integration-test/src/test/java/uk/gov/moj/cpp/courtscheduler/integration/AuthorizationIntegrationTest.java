package uk.gov.moj.cpp.courtscheduler.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.moj.cpp.courtscheduler.integration.utils.StubUtil.setupUserWithOnlyGroup;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Exercises {@code cp-auth-rules-filter:2.0.0} end-to-end:
 * <ul>
 *   <li>action name is resolved from the vendor media type,</li>
 *   <li>identity URL is hit via WireMock,</li>
 *   <li>Drools rules in {@code uk.gov.moj.cpp.courtscheduler.api.accesscontrol.drl/courtscheduler-api.drl} grant or deny access
 *       based on the user's permissions/groups.</li>
 * </ul>
 */
class AuthorizationIntegrationTest extends IntegrationTestBase {

    // LPT-2770 Part A
    private static final String BULK_PATH = "/unconfirmedBookings/bulk";
    private static final String BULK_MT = "application/vnd.courtscheduler.create.unconfirmed.bookings.bulk+json";

    private static final String GET_COURT_SCHEDULE_QUERY =
            "/courtschedule?courtCentreId=" + UUID.randomUUID()
                    + "&sessionStartDate=2026-01-01"
                    + "&sessionEndDate=2026-01-31"
                    + "&pageSize=10&pageNumber=1";

    @Test
    void courtScheduleUser_isAllowedToReadCourtSchedules() {
        final ResponseEntity<String> response = get(
                GET_COURT_SCHEDULE_QUERY,
                COURT_SCHEDULE_USER_ID,
                "application/vnd.courtscheduler.get+json");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void courtScheduleUser_isAllowedToCreateCourtSchedule() {
        final ResponseEntity<String> response = post(
                "/courtschedule",
                COURT_SCHEDULE_USER_ID,
                "application/vnd.courtscheduler.create+json",
                "{\"sessionList\":[],\"repeatPattern\":{\"frequency\":\"ONCE\",\"startDate\":\"2026-06-01\",\"endDate\":\"2026-06-01\"}}");

        // Allowed user passes the auth filter; downstream may still validate the
        // payload — accept any non-403 response (i.e. authorisation didn't block it).
        assertThat(response.getStatusCode()).isNotEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getStatusCode()).isNotEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void deniedUser_cannotReadCourtSchedules() {
        final ResponseEntity<String> response = get(
                GET_COURT_SCHEDULE_QUERY,
                DENIED_USER_ID,
                "application/vnd.courtscheduler.get+json");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void deniedUser_cannotCreateCourtSchedule() {
        final ResponseEntity<String> response = post(
                "/courtschedule",
                DENIED_USER_ID,
                "application/vnd.courtscheduler.create+json",
                "{\"sessionList\":[]}");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void systemUser_isAllowedToCallSystemOnlyAction() {
        // GET /sessions (search.court-schedules-by-id, was /courtschedule/search.court-schedules-by-id) is gated to SYSTEM_USERS
        final ResponseEntity<String> response = get(
                "/sessions?ids=" + UUID.randomUUID(),
                SYSTEM_USER_ID,
                "application/vnd.courtscheduler.search.court-schedules-by-id+json");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void courtScheduleUser_isDeniedFromSystemOnlyAction() {
        // courtScheduleUser is NOT a SYSTEM_USERS member
        final ResponseEntity<String> response = get(
                "/sessions?ids=" + UUID.randomUUID(),
                COURT_SCHEDULE_USER_ID,
                "application/vnd.courtscheduler.search.court-schedules-by-id+json");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    // ---------------------------------------------------------------------
    // LPT-2770 Part A: POST /unconfirmedBookings/bulk is for system users only
    // ---------------------------------------------------------------------

    // I11
    @Test
    void courtScheduleUser_isDeniedTheBulkReservation() {
        assertThat(post(BULK_PATH, COURT_SCHEDULE_USER_ID, BULK_MT, bulkBodyForAnUnknownSession()).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    // I11
    @Test
    void deniedUser_isDeniedTheBulkReservation() {
        assertThat(post(BULK_PATH, DENIED_USER_ID, BULK_MT, bulkBodyForAnUnknownSession()).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    // I11: past the filter, so the unknown session is what refuses it
    @Test
    void systemUser_reachesTheBulkReservation() {
        final ResponseEntity<String> response = post(BULK_PATH, SYSTEM_USER_ID, BULK_MT, bulkBodyForAnUnknownSession());

        assertThat(response.getStatusCode().value()).isEqualTo(422);
        assertThat(response.getBody()).isEqualTo("{\"error\":\"SESSION_NOT_AVAILABLE\"}");
    }

    // I11b: "System Users" (the real users-groups name) is accepted by the bulk rule only
    @Test
    void systemUsersGroupName_reachesTheBulkReservationButNotTheSingleReserve() {
        final UUID realSystemUser = UUID.randomUUID();
        setupUserWithOnlyGroup(realSystemUser.toString(), "System Users");

        final ResponseEntity<String> bulk = post(BULK_PATH, realSystemUser, BULK_MT, bulkBodyForAnUnknownSession());
        assertThat(bulk.getStatusCode()).isNotEqualTo(HttpStatus.FORBIDDEN);
        assertThat(bulk.getStatusCode().value()).isEqualTo(422);

        final ResponseEntity<String> single = post("/unconfirmedBooking", realSystemUser,
                "application/vnd.courtscheduler.create.unconfirmed.booking+json",
                "{\"provisionalSlots\":[{\"courtScheduleId\":\"" + UUID.randomUUID()
                        + "\",\"hearingStartTime\":\"2026-12-22T10:00:00.000Z\"}]}");
        assertThat(single.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private static String bulkBodyForAnUnknownSession() {
        return "{\"requestId\":\"" + UUID.randomUUID() + "\",\"courtScheduleId\":\"" + UUID.randomUUID()
                + "\",\"hearingStartTime\":\"2026-12-22T10:00:00.000Z\",\"numberOfSlots\":1}";
    }
}
