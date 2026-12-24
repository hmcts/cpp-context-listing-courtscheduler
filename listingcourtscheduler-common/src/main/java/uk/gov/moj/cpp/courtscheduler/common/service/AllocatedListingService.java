package uk.gov.moj.cpp.courtscheduler.common.service;

import static java.lang.Integer.parseInt;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;

import uk.gov.moj.cpp.courtscheduler.common.converter.ObjectToJsonObjectConverter;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedListingEachBooked;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedListingTotalBooked;
import uk.gov.moj.cpp.courtscheduler.domain.HearingSlotRequestParam;
import uk.gov.moj.cpp.courtscheduler.domain.IdResponse;
import uk.gov.moj.cpp.courtscheduler.domain.RequestParameterConstant;
import uk.gov.moj.cpp.courtscheduler.repository.AllocatedListingRepository;
import uk.gov.moj.cpp.courtscheduler.repository.BulkReservationRequestRepository;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import org.springframework.transaction.annotation.Transactional;

import org.apache.commons.lang3.tuple.Pair;

@Service
public class AllocatedListingService {

    private static final Logger LOGGER = LoggerFactory.getLogger(AllocatedListingService.class);

    // CRA-468: how long a POST /unconfirmedBookings/bulk request id is remembered for replays.
    /* package */ static final Duration BULK_REQUEST_RETENTION = Duration.ofDays(30);

    @Inject
    private AllocatedListingRepository allocatedListingRepository;

    @Inject
    private CourtScheduleRepository courtScheduleRepository;

    @Inject
    private ObjectToJsonObjectConverter objectToJsonObjectConverter;

    // CRA-468: bulk request ids past their retention are forgotten by the nightly purge.
    @Inject
    private BulkReservationRequestRepository bulkReservationRequestRepository;

    @Transactional
    public Map<String, Integer> getAllocatedListingsByCourtScheduleId(final List<String> courtScheduleIdList) {
        final List<AllocatedListingTotalBooked> allocatedListingTotalBookeds = allocatedListingRepository.getAllocatedListingsByCourtScheduleId(courtScheduleIdList);

        return allocatedListingTotalBookeds.stream()
                .collect(toMap(AllocatedListingTotalBooked::getCourtScheduleId, AllocatedListingTotalBooked::getTotalBooked));
    }

    @Transactional
    public int deleteRedundantRotaData(final int numberOfPreviousMonths) {
        return allocatedListingRepository.deleteRedundantRotaData(numberOfPreviousMonths * 30);
    }

    /**
     * Releases allocated_listings rows whose expiresAt is before today, which gives their
     * sessions the capacity back (it is counted from allocated_listings). ZoneOffset.UTC keeps the cutoff deterministic regardless of the JVM's default
     * zone. Self-healing against a missed daily run, since it isn't scoped to exactly "yesterday".
     */
    @Transactional
    public int purgeExpiredReservedSessions() {
        return courtScheduleRepository.releaseExpiredReservations(LocalDate.now(ZoneOffset.UTC));
    }

    /**
     * CRA-468: forgets POST /unconfirmedBookings/bulk request ids recorded more than
     * {@link #BULK_REQUEST_RETENTION} ago, so that table does not grow without bound. The purge
     * endpoint calls it after {@link #purgeExpiredReservedSessions} has committed.
     *
     * <p>Deliberately not {@code @Transactional}: the repository's delete runs in a transaction of
     * its own, so a failure of it rolls back nothing else and surfaces here, where it is only
     * logged. The release of expired holds is what the purge is for; the next daily run retries
     * the delete. Returns the requests forgotten, or 0 when the delete failed.
     */
    public int forgetOldBulkReservationRequests() {
        try {
            final int forgotten = bulkReservationRequestRepository.deleteRecordedBefore(Instant.now().minus(BULK_REQUEST_RETENTION));
            LOGGER.info("forgot {} bulk reservation request(s) older than {}", forgotten, BULK_REQUEST_RETENTION);
            return forgotten;
        } catch (final DataAccessException failure) {
            LOGGER.warn("could not forget old bulk reservation requests; the next daily run retries", failure);
            return 0;
        }
    }


    public JsonObject getHearingIds(final HearingSlotRequestParam hearingIdsRequest) {
        final Pair<Integer, Set<IdResponse>> hearingIdsResult =
                allocatedListingRepository.findHearingIdsBy(hearingIdsRequest);
        final long resultsCount = hearingIdsResult.getKey();
        int pageSize = parseInt(hearingIdsRequest.pageSize());
        if (pageSize <= 0) {
            pageSize = 1;
        }

        final JsonArrayBuilder jsonHearingIdsArrayBuilder = Json.createArrayBuilder();
        hearingIdsResult.getValue().forEach(idResults ->
                jsonHearingIdsArrayBuilder.
                        add(objectToJsonObjectConverter.
                                convert(idResults)));

        final JsonArray hearingIdsJsonArray = jsonHearingIdsArrayBuilder.build();
        final long pageCount = (long) Math.ceil((double) resultsCount / pageSize);

        return Json.createObjectBuilder()
                .add(RequestParameterConstant.RESULTS.getLabel(), resultsCount)
                .add(RequestParameterConstant.PAGE_COUNT.getLabel(), pageCount)
                .add(RequestParameterConstant.HEARING_IDS.getLabel(), hearingIdsJsonArray)
                .build();
    }

    public Map<String, Integer> getTotalBookedPerCourtScheduleIds(final List<String> courtScheduleIds) {
        final Map<String, Integer> totalBookedPerCourtScheduleIds = new HashMap<>();
        final List<AllocatedListingEachBooked> allocatedListingEachBookeds = allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(courtScheduleIds);

        final Map<String, List<AllocatedListingEachBooked>> allocatedListingEachBookedMap = allocatedListingEachBookeds.stream()
                .collect(groupingBy(AllocatedListingEachBooked::getCourtScheduleId));

        allocatedListingEachBookedMap.keySet().forEach(courtScheduleId ->
            totalBookedPerCourtScheduleIds.put(courtScheduleId, allocatedListingEachBookedMap.get(courtScheduleId).stream().mapToInt(AllocatedListingEachBooked::getDuration).sum())
        );

        return totalBookedPerCourtScheduleIds;
    }

    public List<AllocatedListingEachBooked> getAllocatedListingEachBookedByCourtScheduleId(final String courtScheduleId) {
        return allocatedListingRepository.getAllocatedListingsEachBookedByCourtScheduleId(List.of(courtScheduleId));
    }

}
