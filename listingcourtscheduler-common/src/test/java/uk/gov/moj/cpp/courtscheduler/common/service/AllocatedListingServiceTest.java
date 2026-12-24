package uk.gov.moj.cpp.courtscheduler.common.service;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import uk.gov.moj.cpp.courtscheduler.common.converter.ObjectToJsonObjectConverter;

import uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedListingTotalBooked;
import uk.gov.moj.cpp.courtscheduler.domain.HearingSlotRequestParam;
import uk.gov.moj.cpp.courtscheduler.domain.IdResponse;
import uk.gov.moj.cpp.courtscheduler.domain.RequestParameterConstant;
import uk.gov.moj.cpp.courtscheduler.repository.AllocatedListingRepository;
import uk.gov.moj.cpp.courtscheduler.repository.BulkReservationRequestRepository;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.json.JsonArray;
import jakarta.json.JsonObject;

import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AllocatedListingServiceTest {

    @InjectMocks
    private AllocatedListingService allocatedListingService;

    @Mock
    private AllocatedListingRepository allocatedListingRepository;

    @Mock
    private CourtScheduleRepository courtScheduleRepository;

    @Mock
    private BulkReservationRequestRepository bulkReservationRequestRepository;

    @Spy
    private ObjectToJsonObjectConverter objectToJsonObjectConverter = new uk.gov.moj.cpp.courtscheduler.common.converter.ObjectToJsonObjectConverter(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules());


    private final Long totalBooked = 100L;

    @Test
    void shouldGetAllocatedListingsByCourtScheduleId() {
        final List<String> courtScheduleIds = List.of(randomUUID().toString(), randomUUID().toString());

        when(allocatedListingRepository.getAllocatedListingsByCourtScheduleId(eq(courtScheduleIds))).thenReturn(getAllocatedListingTotalBooked(courtScheduleIds));

        final Map<String, Integer> allocatedListingTotalBookeds = allocatedListingService.getAllocatedListingsByCourtScheduleId(courtScheduleIds);
        courtScheduleIds.forEach(courtScheduleId -> {
            assertTrue(allocatedListingTotalBookeds.containsKey(courtScheduleId));
            assertEquals(totalBooked.intValue(), allocatedListingTotalBookeds.get(courtScheduleId));
        });
        assertEquals(courtScheduleIds.size(), allocatedListingTotalBookeds.size());

        verify(allocatedListingRepository, atLeastOnce()).getAllocatedListingsByCourtScheduleId(eq(courtScheduleIds));
    }

    @Test
    void shouldDeleteRedundantRotaData() {
        final int numberOfPreviousMonthsAndOlder = 6;
        final int numberOfDeleted = 20;
        when(allocatedListingRepository.deleteRedundantRotaData(eq(numberOfPreviousMonthsAndOlder * 30))).thenReturn(numberOfDeleted);

        final int expectedNumberOfDeletion = allocatedListingService.deleteRedundantRotaData(numberOfPreviousMonthsAndOlder);
        verify(allocatedListingRepository, atLeastOnce()).deleteRedundantRotaData(eq(numberOfPreviousMonthsAndOlder * 30));
        assertThat(expectedNumberOfDeletion, is(numberOfDeleted));
    }

    @Test
    void shouldPurgeExpiredReservedSessionsRestoringCapacity() {
        final int numberOfReleased = 3;
        when(courtScheduleRepository.releaseExpiredReservations(any(LocalDate.class))).thenReturn(numberOfReleased);

        final int actual = allocatedListingService.purgeExpiredReservedSessions();

        final org.mockito.ArgumentCaptor<LocalDate> cutoffCaptor = org.mockito.ArgumentCaptor.forClass(LocalDate.class);
        verify(courtScheduleRepository, atLeastOnce()).releaseExpiredReservations(cutoffCaptor.capture());
        assertEquals(LocalDate.now(ZoneOffset.UTC), cutoffCaptor.getValue());
        assertThat(actual, is(numberOfReleased));
    }

    // CRA-468: the purge of holds no longer touches the bulk request table; that is its own step
    @Test
    void shouldNotForgetBulkReservationRequestsInsideThePurgeOfHolds() {
        when(courtScheduleRepository.releaseExpiredReservations(any(LocalDate.class))).thenReturn(2);

        assertThat(allocatedListingService.purgeExpiredReservedSessions(), is(2));
        verifyNoInteractions(bulkReservationRequestRepository);
    }

    // CRA-468: bulk request ids past their retention are forgotten
    @Test
    void shouldForgetBulkReservationRequestsOlderThanTheRetention() {
        when(bulkReservationRequestRepository.deleteRecordedBefore(any(Instant.class))).thenReturn(7);

        final Instant before = Instant.now().minus(AllocatedListingService.BULK_REQUEST_RETENTION);
        final int forgotten = allocatedListingService.forgetOldBulkReservationRequests();
        final Instant after = Instant.now().minus(AllocatedListingService.BULK_REQUEST_RETENTION);

        final org.mockito.ArgumentCaptor<Instant> cutoff = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(bulkReservationRequestRepository).deleteRecordedBefore(cutoff.capture());
        assertTrue(!cutoff.getValue().isBefore(before) && !cutoff.getValue().isAfter(after),
                "cutoff must be now minus the retention, was " + cutoff.getValue());
        assertThat(forgotten, is(7));
    }

    // CRA-468: a failure to forget old bulk requests is logged and answered as 0, never thrown
    @Test
    void shouldAnswerZeroWhenForgettingBulkRequestsFails() {
        when(bulkReservationRequestRepository.deleteRecordedBefore(any(Instant.class)))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("statement timeout"));

        assertThat(allocatedListingService.forgetOldBulkReservationRequests(), is(0));
    }

    private List<AllocatedListingTotalBooked> getAllocatedListingTotalBooked(final List<String> courtScheduleIds) {
        return courtScheduleIds.stream()
                .map(courtScheduleId -> new AllocatedListingTotalBooked()
                        .courtScheduleId(courtScheduleId)
                        .totalBooked(totalBooked.intValue()))
                .toList();
    }


    @Test
    void shouldGetHearingIds() {
        final HearingSlotRequestParam hearingIdsReq =
                new HearingSlotRequestParam("panel",
                        "2024-12-09",
                        "2024-12-09",
                        "BA124-L2",
                        "2025-08-15T10:30:00.000Z",
                        "BA124",
                        "10",
                        "1",
                        "Court-Room-Id-1",
                        "Court-Room-Num-1",
                        "buss",
                        "Court-Session-1",
                        false,
                        null,
                        false,
                        null,
                        null,
                        null);
        final Set<IdResponse> hearingIds = new LinkedHashSet<>();
        hearingIds.add(new IdResponse(randomUUID().toString(), randomUUID().toString(), LocalDate.now(), 1, 1));
        hearingIds.add(new IdResponse(randomUUID().toString(), randomUUID().toString(), LocalDate.now(), 1, 1));
        hearingIds.add(new IdResponse(randomUUID().toString(), randomUUID().toString(), LocalDate.now(), 1, 1));
        final Pair pair = Pair.of(3, hearingIds);
        when(allocatedListingRepository.findHearingIdsBy(eq(hearingIdsReq))).thenReturn(pair);
        final JsonObject hearingIdsJsonObj = allocatedListingService.getHearingIds(hearingIdsReq);

        verify(allocatedListingRepository, atLeastOnce()).findHearingIdsBy(eq(hearingIdsReq));


        assertEquals(3, hearingIdsJsonObj.getInt(RequestParameterConstant.RESULTS.getLabel()));
        assertEquals(1, hearingIdsJsonObj.getInt(RequestParameterConstant.PAGE_COUNT.getLabel()));

        final JsonArray hearingIdsJsonArr = hearingIdsJsonObj.getJsonArray(RequestParameterConstant.HEARING_IDS.getLabel());
        assertEquals(3, hearingIdsJsonArr.size());
        hearingIdsJsonArr.forEach(e ->
        {
            assertTrue(hearingIds.stream().map(IdResponse::hearingId).toList().contains(e.asJsonObject().getString("hearingId")));
            assertTrue(hearingIds.stream().map(IdResponse::courtScheduleId).toList().contains(e.asJsonObject().getString("courtScheduleId")));
        });

    }

}
