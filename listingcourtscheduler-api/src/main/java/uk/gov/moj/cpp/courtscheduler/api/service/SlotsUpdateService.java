package uk.gov.moj.cpp.courtscheduler.api.service;

import static java.lang.String.format;
import static jakarta.json.Json.createArrayBuilder;
import static jakarta.json.Json.createObjectBuilder;
import static uk.gov.moj.cpp.courtscheduler.exception.ExtendMultidayHearingException.ErrorCode.COURTROOM_NOT_FOUND;
import static uk.gov.moj.cpp.courtscheduler.exception.ExtendMultidayHearingException.ErrorCode.NO_AVAILABILITY;

import uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedSlot;
import uk.gov.moj.cpp.courtscheduler.openapi.model.ChangeCourtRoomForMultidayHearingRequest;
import uk.gov.moj.cpp.courtscheduler.domain.ChangeCourtRoomForMultidayHearingResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtRoom;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CrownFallbackRequest;
import uk.gov.moj.cpp.courtscheduler.domain.CrownFallbackResponse;
import uk.gov.moj.cpp.courtscheduler.domain.CrownFallbackSearchResult;
import uk.gov.moj.cpp.courtscheduler.domain.CrownFallbackSessionDetails;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CrownSearchAndBookRequest;
import uk.gov.moj.cpp.courtscheduler.domain.CrownSearchAndBookResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Hearing;
import uk.gov.moj.cpp.courtscheduler.openapi.model.ListHearingSlotsResponse;
import uk.gov.moj.cpp.courtscheduler.openapi.model.MagsSearchAndBookRequest;
import uk.gov.moj.cpp.courtscheduler.domain.MagsSearchAndBookResponse;
import uk.gov.moj.cpp.courtscheduler.domain.BookedPastSession;
import uk.gov.moj.cpp.courtscheduler.openapi.model.RequestedDay;
import uk.gov.moj.cpp.courtscheduler.openapi.model.RequestedSlots;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Result;
import uk.gov.moj.cpp.courtscheduler.common.service.ExtendMultidayHearingService;
import uk.gov.moj.cpp.courtscheduler.common.service.ReferenceDataCache;
import uk.gov.moj.cpp.courtscheduler.common.utils.SessionAvailability;
import uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils;
import uk.gov.moj.cpp.courtscheduler.exception.CourtScheduleIdNotMatchingException;
import uk.gov.moj.cpp.courtscheduler.exception.CrownFallbackInvalidRequestException;
import uk.gov.moj.cpp.courtscheduler.exception.CrownFallbackNoSessionException;
import uk.gov.moj.cpp.courtscheduler.exception.ExtendMultidayHearingException;
import uk.gov.moj.cpp.courtscheduler.exception.MoveHearingToPastDateNoSessionException;
import uk.gov.moj.cpp.courtscheduler.exception.NoAllocationOnDateException;
import uk.gov.moj.cpp.courtscheduler.exception.NoSessionAvailableException;
import uk.gov.moj.cpp.courtscheduler.exception.ProvisionalSlotNotFoundException;
import uk.gov.moj.cpp.courtscheduler.exception.SlotsBookException;
import uk.gov.moj.cpp.courtscheduler.persist.entity.AllocatedListing;
import uk.gov.moj.cpp.courtscheduler.repository.AllocatedListingRepository;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;
import uk.gov.moj.cpp.courtscheduler.repository.ProvisionalBookingRepository;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import jakarta.inject.Inject;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;

import org.apache.commons.collections.CollectionUtils;
import org.owasp.encoder.Encode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
@org.springframework.transaction.annotation.Transactional
public class SlotsUpdateService {

    private static final Logger LOGGER = LoggerFactory.getLogger(SlotsUpdateService.class);
    private static final int MINUTES_IN_DAY = 360;
    private static final int MIN_DURATION_MINUTES = 1;
    private static final int MAX_SINGLE_DAY_MINUTES = 360;

    public static final String HEARING_DATE = "hearingDate";
    public static final String COURT_SCHEDULE_ID = "courtScheduleId";
    public static final String SCHEDULES = "schedules";

    private static final String SOURCE_MOVE_TO_PAST_DATE = "MOVE_TO_PAST_DATE";
    private static final String SOURCE_NONPOLICE = "NONPOLICE";
    private static final String SOURCE_MOVE = "MOVE";
    private static final String SOURCE_CHANGE_COURT_ROOM_MULTIDAY = "CHANGE_COURT_ROOM_MULTIDAY";
    private static final String SOURCE_MULTIDAY_COURTROOM_CHANGE = "MULTIDAY_COURTROOM_CHANGE";
    // SPRDT-1159 single-day Crown fallback allocations: EXEMPT_SAB = overbooking-exempt
    // search-and-book onto an existing session; AUTO_CREATE_SAB = booked onto a session created
    // on the fly. Stamped on allocated_listings.source; the caller's CROWN_FB_* label stays on
    // the response/logs only.
    private static final String SOURCE_EXEMPT_SAB = "EXEMPT_SAB";
    private static final String SOURCE_AUTO_CREATE_SAB = "AUTO_CREATE_SAB";
    private static final String JURISDICTION_MAGISTRATES = "MAGISTRATES";

    @Inject
    private CourtScheduleRepository courtScheduleRepository;
    @Inject
    private ProvisionalBookingRepository provisionalBookingRepository;
    @Inject
    private AllocatedListingRepository allocatedListingRepository;
    @Inject
    private ExtendMultidayHearingService extendMultidayHearingService;
    @Inject
    private ReferenceDataCache referenceDataCache;

    public JsonObject update(final List<AllocatedSlot> slots) {
        final Result slotUpdateResult;
        if (isBookingBasedSlot(slots)) {
            final AllocatedSlot singleBookingSlot = slots.get(0);
            final List<String> bookingSlots = List.of(singleBookingSlot.getBookingId());
            final Map<String, Instant> provisionalBookingCourtScheduleInfo = resolveBookingSessions(singleBookingSlot.getBookingId());

            final List<String> provisionalBookingCourtScheduleIdList = new ArrayList<>(provisionalBookingCourtScheduleInfo.keySet());

            if (CollectionUtils.isEmpty(provisionalBookingCourtScheduleIdList)) {
                throw new ProvisionalSlotNotFoundException(format("There is no provisional slot with this bookingId : %s", bookingSlots));
            }

            final List<String> slotsCourtScheduleIdList = slots.stream()
                    .map(AllocatedSlot::getCourtScheduleId)
                    .sorted()
                    .toList();

            if (!isCourtScheduleIdsMatching(slotsCourtScheduleIdList, provisionalBookingCourtScheduleIdList)) {
                throw new CourtScheduleIdNotMatchingException(format("courtScheduleIds not matching. slotsCourtScheduleIdList : %s, provisionalBookingCourtScheduleIdList : %s",
                        slotsCourtScheduleIdList, provisionalBookingCourtScheduleIdList));
            }

            slots.forEach(allocatedSlot -> {
                final Instant date = provisionalBookingCourtScheduleInfo.get(allocatedSlot.getCourtScheduleId());
                if (date != null) {
                    allocatedSlot.setHearingStartTime(DateUtils.toIsoString(date));
                }
            });

            slotUpdateResult = courtScheduleRepository.saveBookedSlots(slots, true, false);
        } else {
            slotUpdateResult = courtScheduleRepository.saveBookedSlots(slots, false, false);
        }

        final JsonArrayBuilder hearingDaysJsonArrBuilder = createArrayBuilder();
        slotUpdateResult.getHearingDayCourtSchedules().forEach( (day, schedule) -> {
            final JsonObject hearingDaySchedule = createObjectBuilder().add(HEARING_DATE, day).add(COURT_SCHEDULE_ID, schedule).build();
            hearingDaysJsonArrBuilder.add(hearingDaySchedule);
        });

        return createObjectBuilder().add(SCHEDULES, hearingDaysJsonArrBuilder).build();
    }

    /**
     * Resolves a bookingId to {@code courtScheduleId → hearingStartTime} for every session the
     * clerk picked, reservations first and legacy {@code provisional_booking} as the fallback —
     * the same two-source shape {@code ProvisionalBookingService.fetchProvisionalSlots} uses.
     *
     * <p>A reservation is an {@code allocated_listings} row whose {@code hearing_id} is the minted
     * bookingId and whose {@code expires_at} is non-null; it carries both the court schedule id
     * and the hearing start time, so it answers this question directly. Since reserve-a-slot
     * shipped no {@code provisional_booking} row is written any more, so for a new booking the
     * legacy table is always empty — reading it alone made every reservation-backed booking
     * impossible to confirm.
     *
     * <p>Drafts saved before reserve-a-slot shipped have only the legacy row and no TTL, so the
     * fallback is permanent. An empty result from both sources is the genuine "nothing held"
     * case and the caller raises {@link ProvisionalSlotNotFoundException}.
     */
    private Map<String, Instant> resolveBookingSessions(final String bookingId) {
        final Map<String, Instant> fromReservations = new LinkedHashMap<>();
        allocatedListingRepository.findByBookingId(bookingId).stream()
                .filter(row -> row.getExpiresAt() != null)
                .forEach(row -> fromReservations.put(row.getCourtScheduleId(), row.getHearingStartTime()));

        if (!fromReservations.isEmpty()) {
            return fromReservations;
        }
        return provisionalBookingRepository.getCourtScheduleInfo(List.of(bookingId));
    }

    public ListHearingSlotsResponse listHearingSlots(final RequestedSlots hearingSlots) {

        final ListHearingSlotsResponse response = new ListHearingSlotsResponse();

        final List<Hearing> listHearingSlots = courtScheduleRepository.updateListHearingSlots(hearingSlots);

        response.setHearings(listHearingSlots);

        return response;
    }

    public CrownFallbackResponse crownFallbackSearchAndBook(final CrownFallbackRequest request) {
        LOGGER.info("[CROWN-FB] Received - hearingId: {}, centre: {}, date: {}, durationMins: {}, room: {}, source: {}",
                Encode.forJava(request.getHearingId()), Encode.forJava(request.getCourtCentreId()), request.getHearingDate(),
                request.getDurationInMinutes(), Encode.forJava(request.getCourtRoomId()), request.getSource());

        validateCrownFallbackRequest(request);

        final Optional<AllocatedListing> existing = courtScheduleRepository.findAllocatedListingByHearingId(request.getHearingId());
        if (existing.isPresent()) {
            LOGGER.info("[CROWN-FB] Idempotent hit - hearingId: {} already allocated to courtScheduleId: {}",
                    Encode.forJava(request.getHearingId()), Encode.forJava(existing.get().getCourtScheduleId()));
            return toResponseFromExisting(existing.get());
        }

        final Optional<CrownFallbackSearchResult> found = searchCrownFallbackSession(request);

        // SPRDT-1159: no bookable session on the requested date/room -> create one on the fly from
        // the request parameters (FINAL when a courtRoomId was supplied, DRAFT otherwise) so the
        // hearing allocates onto it in this same response.
        final CrownFallbackSearchResult searchResult = found.orElseGet(() -> autoCreateSession(request));

        // allocated_listings.source records HOW the allocation was made: EXEMPT_SAB for an
        // overbooking-exempt search-and-book onto an existing session, AUTO_CREATE_SAB when the
        // session was created on the fly. The caller's CROWN_FB_* label stays on the response
        // and in the logs for per-caller traceability.
        final String allocationSource = found.isPresent() ? SOURCE_EXEMPT_SAB : SOURCE_AUTO_CREATE_SAB;

        final CourtSchedule session = searchResult.session();
        persistSingleDayBooking(request, session, allocationSource, true);

        // The existing saveBookedSlots pipeline doesn't reliably propagate the slot's source to
        // allocated_listings.source (observed null on IT in some branches of
        // getUpdatedAllocatedSlots). Force it explicitly so the EXEMPT_SAB / AUTO_CREATE_SAB
        // marker is guaranteed on the DB row.
        allocatedListingRepository.updateSourceByHearingId(
                request.getHearingId(), allocationSource);

        LOGGER.info("[CROWN-FB] Success - hearingId: {}, courtScheduleId: {}, isDraft: {}, overbooked: {}, source: {}, allocationSource: {}",
                Encode.forJava(request.getHearingId()), Encode.forJava(session.getCourtScheduleId()), session.getDraft(),
                searchResult.overbooked(), request.getSource(), allocationSource);

        return toResponse(request, searchResult);
    }

    /**
     * The single-day search shared by the fresh booking ({@link #crownFallbackSearchAndBook}) and the
     * single-day MOVE ({@link #crownSingleDayMove}). It has NO availability predicate (SPRDT-1159), so
     * a hearing's own already-booked minutes can never make it miss a session.
     */
    private Optional<CrownFallbackSearchResult> searchCrownFallbackSession(final CrownFallbackRequest request) {
        return courtScheduleRepository.searchCrownFallbackSlots(
                request.getCourtCentreId(),
                request.getHearingDate(),
                request.getDurationInMinutes(),
                request.getCourtRoomId(),
                request.getEarliestHearingTime());
    }

    /**
     * Builds the single-day allocation slot for {@code session} and persists it. {@code allocationSource}
     * is stamped on the slot, which {@code CourtScheduleRepositoryImpl#saveAllocatedListing} copies
     * verbatim onto the new allocated_listings row.
     *
     * <p>{@code releaseExistingHearingAllocations=true} is the fresh booking (the hearing holds no
     * row, so the repository's hearing-wide release is a no-op). The MOVE passes {@code false}: it
     * has already released the hearing's old rows through {@code releaseOldAllocatedListings}, so
     * the save must not release a second time.</p>
     */
    private void persistSingleDayBooking(final CrownFallbackRequest request, final CourtSchedule session,
                                         final String allocationSource,
                                         final boolean releaseExistingHearingAllocations) {
        final List<AllocatedSlot> slots = new ArrayList<>(List.of(buildAllocatedSlot(request, session, allocationSource)));
        final Result persistResult = releaseExistingHearingAllocations
                ? courtScheduleRepository.saveBookedSlots(slots, false, false)
                : courtScheduleRepository.saveBookedSlots(slots, false, false, false);
        if (!Boolean.TRUE.equals(persistResult.getSuccess())) {
            throw new CrownFallbackNoSessionException(
                    "Crown fallback failed to persist allocation for hearingId " + request.getHearingId()
                            + ": " + persistResult.getMsg());
        }
    }

    /**
     * SPRDT-1159: creates a session on the fly when the fallback search finds nothing — FINAL when
     * the request carries a courtRoomId, DRAFT otherwise — so the hearing allocates onto it in the
     * same response. SPRDT-1670: the courtroom is resolved from reference data before anything is
     * written. Logged at ERROR with a stable marker so auto-created sessions are traceable.
     */
    private CrownFallbackSearchResult autoCreateSession(final CrownFallbackRequest request) {
        final CrownFallbackSessionDetails details = resolveAutoSessionDetails(request);
        final Optional<CrownFallbackSearchResult> created = courtScheduleRepository.createCrownFallbackSession(request, details);
        if (created.isEmpty()) {
            throw new CrownFallbackNoSessionException(
                    "No Crown session available at courtCentreId=" + request.getCourtCentreId()
                            + " on " + request.getHearingDate()
                            + " and auto-creation was not possible: reference data gave no courtroom,"
                            + " the centre has no session to copy metadata from and the request carried no ouCode");
        }
        final CourtSchedule session = created.get().session();
        LOGGER.error("[CROWN-FB][AUTO-SESSION] No bookable session found — auto-created {} session"
                        + " courtScheduleId={} at courtCentreId={} courtRoomId={} on {} for hearingId={} (source={})",
                Boolean.TRUE.equals(session.getDraft()) ? "DRAFT" : "FINAL",
                Encode.forJava(session.getCourtScheduleId()), Encode.forJava(request.getCourtCentreId()), Encode.forJava(session.getCourtRoomId()),
                request.getHearingDate(), Encode.forJava(request.getHearingId()), request.getSource());
        return created.get();
    }

    /**
     * SPRDT-1670: the room-dependent fields of a session created on the fly come from CP reference
     * data, as {@code courtscheduler.create} takes them, never from another session of the centre.
     * <ul>
     *   <li>A courtroom was requested: its membership of the request's court centre. No match
     *       (unknown room, or a room of another centre) refuses with 422 {@code COURTROOM_NOT_FOUND}.</li>
     *   <li>No courtroom requested (DRAFT session): the centre's courtroom with the lowest
     *       reference-data room number. A request without a courtroom is never refused: when the
     *       centre has no courtroom in reference data, or reference data cannot be read, the result
     *       is {@link CrownFallbackSessionDetails#unresolved()}.</li>
     * </ul>
     */
    private CrownFallbackSessionDetails resolveAutoSessionDetails(final CrownFallbackRequest request) {
        final String courtRoomId = request.getCourtRoomId();
        final String courtCentreId = request.getCourtCentreId();
        if (courtRoomId == null || courtRoomId.isBlank()) {
            return firstCourtRoomOfCentre(request)
                    .map(SlotsUpdateService::toSessionDetails)
                    .orElseGet(CrownFallbackSessionDetails::unresolved);
        }
        return referenceDataCache.getCpCourtRoomByCourtRoomIdAndCourtCentreId(courtRoomId, courtCentreId)
                .map(SlotsUpdateService::toSessionDetails)
                .orElseThrow(() -> {
                    LOGGER.warn("[CROWN-FB][AUTO-SESSION] Refused - courtRoomId={} is not in reference data for courtCentreId={} (hearingId={}, source={})",
                            Encode.forJava(courtRoomId), Encode.forJava(courtCentreId),
                            Encode.forJava(request.getHearingId()), request.getSource());
                    return new ExtendMultidayHearingException(COURTROOM_NOT_FOUND,
                            "Courtroom " + courtRoomId + " was not found in reference data for court centre " + courtCentreId);
                });
    }

    private Optional<CourtRoom> firstCourtRoomOfCentre(final CrownFallbackRequest request) {
        try {
            return referenceDataCache.getFirstCpCourtRoomByCourtCentreId(request.getCourtCentreId());
        } catch (final RestClientException e) {
            LOGGER.warn("[CROWN-FB][AUTO-SESSION] Reference data could not be read for courtCentreId={} (hearingId={}); creating the DRAFT session without it",
                    Encode.forJava(request.getCourtCentreId()), Encode.forJava(request.getHearingId()), e);
            return Optional.empty();
        }
    }

    private static CrownFallbackSessionDetails toSessionDetails(final CourtRoom courtRoom) {
        return new CrownFallbackSessionDetails(courtRoom.getId(), courtRoom.getCourtroomName(), courtRoom.getCppCourtRoomId(),
                courtRoom.getOucode(), courtRoom.getOucodeL3Name(), courtRoom.getOucodeL2Code());
    }

    private static void validateCrownFallbackRequest(final CrownFallbackRequest request) {
        if (request.getDurationInMinutes() > MAX_SINGLE_DAY_MINUTES) {
            throw new CrownFallbackInvalidRequestException(
                    "Crown fallback search-and-book is single-day only; durationInMinutes="
                            + request.getDurationInMinutes() + " exceeds " + MAX_SINGLE_DAY_MINUTES);
        }
        if (request.getDurationInMinutes() < MIN_DURATION_MINUTES) {
            throw new CrownFallbackInvalidRequestException(
                    "durationInMinutes must be >= 1; got " + request.getDurationInMinutes());
        }
        if (request.getHearingId() == null || request.getCourtCentreId() == null
                || request.getHearingDate() == null || request.getSource() == null) {
            throw new CrownFallbackInvalidRequestException(
                    "hearingId, courtCentreId, hearingDate, and source are required");
        }
    }

    private static AllocatedSlot buildAllocatedSlot(final CrownFallbackRequest request, final CourtSchedule session,
                                                    final String allocationSource) {
        final AllocatedSlot slot = new AllocatedSlot();
        slot.setHearingId(request.getHearingId());
        slot.setCourtScheduleId(session.getCourtScheduleId());
        slot.setCourtRoomUUId(session.getCourtRoomId());
        // ouCode is carried by the session (courtscheduler is the source of truth); the caller only supplies courtCentreId.
        slot.setOuCode(session.getOuCode());
        slot.setDuration(request.getDurationInMinutes());
        slot.setSessionDate(session.getSessionDate().toString());
        slot.setSource(allocationSource);
        // SPRDT-1283: allocated_listings reflects the SESSION — the requested time survives only
        // when it falls inside the session window (the same clamp rule getAdjustedHearingStartTime
        // applies on the other booking paths). The listing viewstore keeps the user-supplied time
        // regardless (SPRDT-1274); the two stores diverging on out-of-window times is accepted.
        slot.setHearingStartTime(resolveAllocatedListingStartTime(request, session));
        return slot;
    }

    private static String resolveAllocatedListingStartTime(final CrownFallbackRequest request, final CourtSchedule session) {
        final String sessionStartIso = session.getSessionStartTime() != null
                ? DateUtils.toIsoString(session.getSessionStartTime()) : null;
        if (request.getEarliestHearingTime() == null || request.getEarliestHearingTime().isBlank()) {
            return sessionStartIso;
        }
        if (session.getSessionStartTime() == null || session.getSessionEndTime() == null) {
            return request.getEarliestHearingTime();
        }
        try {
            // toOffsetDateTime keeps the TRUE instant (lenient zoned parse); toExactTimestamp would
            // re-stamp the UTC wall-clock as local time and shift the epoch on non-UTC JVMs.
            final Instant requested = DateUtils.toOffsetDateTime(request.getEarliestHearingTime()).toInstant();
            final boolean withinSession = !requested.isBefore(session.getSessionStartTime().toInstant())
                    && !requested.isAfter(session.getSessionEndTime().toInstant());
            return withinSession ? request.getEarliestHearingTime() : sessionStartIso;
        } catch (final DateTimeParseException e) {
            LOGGER.warn("[CROWN-FB] Unparseable earliestHearingTime '{}' — allocated_listings takes the session start time",
                    request.getEarliestHearingTime());
            return sessionStartIso;
        }
    }

    /**
     * SPRDT-1274: courtRoomId is the session's court_room_id UUID. It was previously squeezed
     * through Integer.valueOf, which silently returned null for every real (UUID) room — so the
     * caller could never inject the courtroom into its hearing days. Draft sessions stay roomless
     * (ADR-005): the room is only settled at allocation.
     */
    private static CrownFallbackResponse toResponse(final CrownFallbackRequest request, final CrownFallbackSearchResult result) {
        return toResponse(request, result, request.getSource());
    }

    /** As {@link #toResponse(CrownFallbackRequest, CrownFallbackSearchResult)}, with the response {@code source} overridden. */
    private static CrownFallbackResponse toResponse(final CrownFallbackRequest request, final CrownFallbackSearchResult result,
                                                    final String source) {
        return toFullResponse(request.getHearingId(), result.session(), request.getDurationInMinutes(),
                source, result.overbooked());
    }

    /** Every single-day response field filled from the booked {@code session} (the room stays null for a draft, ADR-005). */
    private static CrownFallbackResponse toFullResponse(final String hearingId, final CourtSchedule session,
                                                        final Integer durationInMinutes, final String source,
                                                        final boolean overbooked) {
        return new CrownFallbackResponse(
                hearingId,
                session.getCourtScheduleId(),
                Boolean.TRUE.equals(session.getDraft()) ? null : session.getCourtRoomId(),
                session.getSessionDate().toString(),
                session.getSessionStartTime() != null
                        ? DateUtils.toIsoString(session.getSessionStartTime()) : null,
                session.getSessionEndTime() != null
                        ? DateUtils.toIsoString(session.getSessionEndTime()) : null,
                durationInMinutes,
                session.getDraft(),
                session.getBusinessType(),
                source,
                overbooked);
    }

    private static CrownSearchAndBookResponse toSearchAndBookResponse(final CrownFallbackResponse fallbackResponse) {
        return new CrownSearchAndBookResponse(
                fallbackResponse.hearingId(), fallbackResponse.courtScheduleId(),
                fallbackResponse.source(), Collections.emptyList(),
                fallbackResponse.courtRoomId(), fallbackResponse.sessionDate(),
                fallbackResponse.sessionStartTime(), fallbackResponse.sessionEndTime(),
                fallbackResponse.durationInMinutes(), fallbackResponse.isDraft(),
                fallbackResponse.businessType(), fallbackResponse.overbooked());
    }

    private CrownFallbackResponse toResponseFromExisting(final AllocatedListing existing) {
        final String startIso = existing.getHearingStartTime() != null
                ? DateUtils.toIsoString(existing.getHearingStartTime()) : null;
        final String sessionDate = startIso != null && startIso.length() >= 10 ? startIso.substring(0, 10) : null;
        // SPRDT-1274: allocated_listings carries the legacy Integer room NUMBER, not the room UUID
        // the caller needs — resolve the UUID from the allocated session itself. NB
        // findCourtScheduleById converts via convertForOverbooking, which drops the room, so the
        // full-fields list lookup is used instead.
        final Optional<CourtSchedule> session = courtScheduleRepository
                .getCourtSchedulesByIdList(List.of(existing.getCourtScheduleId()))
                .stream()
                .findFirst();
        final Boolean isDraft = session.map(CourtSchedule::getDraft).orElse(null);
        final String courtRoomUuid = session
                .filter(s -> !Boolean.TRUE.equals(s.getDraft()))
                .map(CourtSchedule::getCourtRoomId)
                .orElse(null);
        return new CrownFallbackResponse(
                existing.getHearingId(),
                existing.getCourtScheduleId(),
                courtRoomUuid,
                sessionDate,
                startIso,
                null,
                existing.getDuration(),
                isDraft,
                existing.getRotaBusinessType(),
                existing.getSource(),
                false);
    }

    /**
     * CROWN search-and-book (SPRDT-1089, AC1/AC2/AC3/AC6).
     * Single-day: a fresh booking when the hearing holds no allocated_listings row, otherwise an
     * idempotent answer or a MOVE ({@link #crownSingleDayHeldSearchAndBook}); multi-day consecutive
     * weekdays from the optional anchor, else searched across the court centre.
     */
    public CrownSearchAndBookResponse crownSearchAndBook(final CrownSearchAndBookRequest request) {
        LOGGER.info("[CROWN-SAB] hearingId: {}, centre: {}, date: {}, endDate: {}, durationMins: {}, anchor: {}, source: {}",
                Encode.forJava(request.getHearingId()), Encode.forJava(request.getCourtCentreId()), request.getHearingDate(), request.getEndDate(),
                request.getDurationInMinutes(), Encode.forJava(request.getCourtScheduleId()), request.getSource());

        if (isMultiDay(request.getDurationInMinutes(), request.getHearingDate(), request.getEndDate())) {
            return crownMultiDaySearchAndBook(request);
        }

        // SPRDT-1539 (H23): a hearing holding ANY allocated_listings row (findByHearingId — all of
        // them, since an earlier multi-day block leaves several) is answered or moved by
        // crownSingleDayHeldSearchAndBook; it never gets the old null-field "idempotent hit".
        final List<AllocatedListing> heldAllocations =
                allocatedListingRepository.findByHearingId(request.getHearingId());
        if (!heldAllocations.isEmpty()) {
            return crownSingleDayHeldSearchAndBook(request, heldAllocations);
        }

        // No row held: delegate to the existing single-day CROWN engine (crownFallbackSearchAndBook),
        // which searches (searchCrownFallbackSlots) and books. It requires a source; a single-day
        // request without one is rejected there (CrownFallbackInvalidRequestException) — a known single
        // session is a list.hearings-in-sessions case, not search-and-book.
        return toSearchAndBookResponse(crownFallbackSearchAndBook(toCrownFallbackRequest(request)));
    }

    /**
     * SPRDT-1539 (H23): single-day request for a hearing that already holds one or more
     * allocated_listings rows. Each row's session is resolved with the full-fields lookup
     * ({@code getCourtSchedulesByIdList}; {@code findCourtScheduleById} drops the room).
     *
     * <ul>
     *   <li>Exactly one row held and its session matches the request ({@link #matchesSingleDayRequest}):
     *       idempotent — no writes, full single-day answer built from that session.</li>
     *   <li>Otherwise a MOVE ({@link #crownSingleDayMove}), which also shrinks an old multi-day block
     *       to the one requested day.</li>
     * </ul>
     */
    private CrownSearchAndBookResponse crownSingleDayHeldSearchAndBook(
            final CrownSearchAndBookRequest request, final List<AllocatedListing> heldAllocations) {
        final List<String> heldIds = heldAllocations.stream().map(AllocatedListing::getCourtScheduleId).distinct().toList();
        final Map<String, CourtSchedule> heldSessionById = new LinkedHashMap<>();
        courtScheduleRepository.getCourtSchedulesByIdList(heldIds)
                .forEach(session -> heldSessionById.putIfAbsent(session.getCourtScheduleId(), session));

        final Optional<CourtSchedule> matchingHeldSession = findMatchingHeldSession(request, heldAllocations, heldSessionById);

        if (heldAllocations.size() == 1 && matchingHeldSession.isPresent()) {
            final AllocatedListing allocation = heldAllocations.get(0);
            final CourtSchedule session = matchingHeldSession.get();
            LOGGER.info("[CROWN-SAB] Idempotent hit - hearingId: {} already allocated to courtScheduleId: {} on the requested date/room",
                    Encode.forJava(request.getHearingId()), Encode.forJava(allocation.getCourtScheduleId()));
            return toSearchAndBookResponse(toFullResponse(
                    request.getHearingId(), session, allocation.getDuration(), allocation.getSource(),
                    isOverbookedExcludingOwnMinutes(session, heldAllocations, request.getDurationInMinutes(), false)));
        }

        return crownSingleDayMove(request, heldAllocations, heldSessionById);
    }

    /** First held session (in row order, so the choice is deterministic) that matches the request; a row whose session is missing never matches. */
    private static Optional<CourtSchedule> findMatchingHeldSession(
            final CrownSearchAndBookRequest request, final List<AllocatedListing> heldAllocations,
            final Map<String, CourtSchedule> heldSessionById) {
        return heldAllocations.stream()
                .map(allocation -> heldSessionById.get(allocation.getCourtScheduleId()))
                .filter(session -> session != null && matchesSingleDayRequest(request, session))
                .findFirst();
    }

    /**
     * A held session "matches" a single-day request when it sits on the requested date and, if the
     * request names a courtroom, is in that room AND is FINAL (a DRAFT session holds no room, ADR-005,
     * so it cannot satisfy a room request). Without a courtroom the date alone decides.
     */
    private static boolean matchesSingleDayRequest(final CrownSearchAndBookRequest request, final CourtSchedule session) {
        if (request.getHearingDate() == null || !request.getHearingDate().equals(session.getSessionDate())) {
            return false;
        }
        final String requestedRoom = request.getCourtRoomId();
        if (requestedRoom == null || requestedRoom.isBlank()) {
            return true;
        }
        return requestedRoom.equals(session.getCourtRoomId()) && !Boolean.TRUE.equals(session.getDraft());
    }

    /**
     * SPRDT-1539 (H23): single-day MOVE. Search BEFORE release (as {@link #crownMultiDayMove} and
     * moveHearingToPastDate do), so a miss never orphans the hearing:
     * <ol>
     *   <li>Target = the held session that matches the request, when there is one (no search);
     *       else the same search a fresh single-day booking runs; else auto-create exactly as the fresh
     *       path does (FINAL with a room, DRAFT without).</li>
     *   <li>Auto-create impossible: 422 NO_AVAILABILITY on the requested date, existing allocation untouched.</li>
     *   <li>Release ALL the hearing's old rows (payback via {@code releaseOldAllocatedListings}), then
     *       persist ONE row with source MOVE and the request's duration.</li>
     * </ol>
     */
    private CrownSearchAndBookResponse crownSingleDayMove(
            final CrownSearchAndBookRequest request, final List<AllocatedListing> heldAllocations,
            final Map<String, CourtSchedule> heldSessionById) {
        LOGGER.info("[CROWN-SAB] Single-day move - hearingId: {}, held allocation(s): {}, date: {}, room: {}",
                Encode.forJava(request.getHearingId()), heldAllocations.size(), request.getHearingDate(),
                Encode.forJava(request.getCourtRoomId()));

        final CrownFallbackRequest fallbackRequest = toCrownFallbackRequest(request);
        // Before any write: a 0-minute / dateless / source-less request must not persist a row.
        validateCrownFallbackRequest(fallbackRequest);

        final Optional<CourtSchedule> matchingHeldSession = findMatchingHeldSession(request, heldAllocations, heldSessionById);
        final CrownFallbackSearchResult target;
        if (matchingHeldSession.isPresent()) {
            // Its capacity already holds this hearing's own minutes, so a search could wrongly skip it
            // (and its availability would read low): keep it, no search.
            final CourtSchedule session = matchingHeldSession.get();
            target = new CrownFallbackSearchResult(session,
                    isOverbookedExcludingOwnMinutes(session, heldAllocations, request.getDurationInMinutes(), false));
        } else {
            final Optional<CrownFallbackSearchResult> found = searchCrownFallbackSession(fallbackRequest);
            target = found
                    .map(result -> withOwnMinutesExcluded(result, heldSessionById, heldAllocations, request.getDurationInMinutes()))
                    .orElseGet(() -> autoCreateSessionForMove(fallbackRequest));
        }

        // Old rows go only now that a target exists. Payback restores the freed sessions' capacity.
        courtScheduleRepository.releaseOldAllocatedListings(request.getHearingId());
        // source=MOVE is stamped on the slot, so it is written with the new row. The save is the
        // no-release variant: the release above already removed every old row, and a second
        // hearing-wide release inside the save would be redundant.
        persistSingleDayBooking(fallbackRequest, target.session(), SOURCE_MOVE, false);

        LOGGER.info("[CROWN-SAB] Single-day move - hearingId: {}, now on courtScheduleId: {}, isDraft: {}, overbooked: {}",
                Encode.forJava(request.getHearingId()), Encode.forJava(target.session().getCourtScheduleId()),
                target.session().getDraft(), target.overbooked());
        return toSearchAndBookResponse(toResponse(fallbackRequest, target, SOURCE_MOVE));
    }

    /**
     * The fresh path's auto-create, with its "impossible" outcome (no session to copy from and no
     * ouCode on the request) turned into 422 NO_AVAILABILITY [requested date] — the flat body the
     * multi-day move/resize uses. Only the auto-create call is wrapped: a persist failure is a
     * different error and keeps its own type.
     */
    private CrownFallbackSearchResult autoCreateSessionForMove(final CrownFallbackRequest request) {
        try {
            return autoCreateSession(request);
        } catch (final CrownFallbackNoSessionException e) {
            LOGGER.info("[CROWN-SAB] Single-day move - hearingId: {}, no session found or creatable on {}; existing allocation left intact, 422 NO_AVAILABILITY",
                    Encode.forJava(request.getHearingId()), request.getHearingDate());
            throw new ExtendMultidayHearingException(NO_AVAILABILITY, e.getMessage(), List.of(request.getHearingDate()));
        }
    }

    /**
     * The search has no availability predicate, so it cannot MISS a session the hearing already holds;
     * but when it returns one (e.g. the hearing's own DRAFT at the requested room), its
     * {@code overbooked} flag is computed from an availability that still counts this hearing's own
     * minutes. Recompute the flag without them.
     */
    private static CrownFallbackSearchResult withOwnMinutesExcluded(
            final CrownFallbackSearchResult found, final Map<String, CourtSchedule> heldSessionById,
            final List<AllocatedListing> heldAllocations, final int requiredMinutes) {
        final CourtSchedule heldSession = heldSessionById.get(found.session().getCourtScheduleId());
        if (heldSession == null) {
            return found;
        }
        return new CrownFallbackSearchResult(found.session(),
                isOverbookedExcludingOwnMinutes(heldSession, heldAllocations, requiredMinutes, found.overbooked()));
    }

    /**
     * Whether booking {@code requiredMinutes} on {@code heldSession} overbooks it once the hearing's own
     * held minutes are given back ({@link #reclaimHearingsOwnCapacity}). {@code fallback} is returned
     * when the session's capacity fields cannot support the arithmetic (all-day split, or no
     * max/booked figures).
     */
    private static boolean isOverbookedExcludingOwnMinutes(
            final CourtSchedule heldSession, final List<AllocatedListing> heldAllocations,
            final int requiredMinutes, final boolean fallback) {
        if (Boolean.TRUE.equals(heldSession.getAllDaySplit())
                || heldSession.getMaxDuration() == null || heldSession.getTotalBooked() == null) {
            return fallback;
        }
        reclaimHearingsOwnCapacity(List.of(heldSession), heldAllocations);
        return getEffectiveAvailableDuration(heldSession) < requiredMinutes;
    }

    /**
     * Multi-day CROWN search-and-book (SPRDT-1089, AC2/AC3), plus the STE ns-ste-ccm-34 fix:
     * a multi-day hearing may already have allocated_listings rows — one per booked day, so
     * {@code findAllocatedListingByHearingId} (single Optional) is the wrong lookup here.
     *
     * <p>SPRDT-1273: with existing rows the decision is driven by the hearing's CURRENT allocation
     * state (its booked block), never by the payload's anchor courtScheduleId:</p>
     * <ul>
     *   <li>No existing rows: fresh search-and-book (unchanged AC2/AC3 behaviour — capacity never
     *       blocks, the court-calendar always-assign rule).</li>
     *   <li>Existing rows AND the requested start date equals the block's FIRST (earliest) session
     *       date: a RESIZE — delegated to {@link ExtendMultidayHearingService}, which no-ops when
     *       the end date is unchanged, EXTENDs by booking only the tail days (into the requested
     *       main courtroom when supplied; capacity never blocks since SPRDT-1572, 422
     *       NO_AVAILABILITY only when a tail day has no matching session) and
     *       SHRINKs by releasing only the tail rows. Untouched days keep their sessions AND their
     *       rooms, so per-day room changes made via change-court-room-for-multiday-hearing survive.</li>
     *   <li>Existing rows AND a different start date: a MOVE. Search + validate the new consecutive
     *       run BEFORE releasing the prior allocation (mirrors moveHearingToPastDate's
     *       search-before-release ordering, so a search miss never orphans the hearing), then
     *       release via the existing payback logic and book, stamping source=MOVE directly on the
     *       persisted rows. No qualifying run: 422 NO_AVAILABILITY for an allocated block edited
     *       with a courtroom (SPRDT-1572), else an empty answer with the allocation intact.</li>
     * </ul>
     */
    private CrownSearchAndBookResponse crownMultiDaySearchAndBook(final CrownSearchAndBookRequest request) {
        final List<AllocatedListing> existingAllocations =
                allocatedListingRepository.findByHearingId(request.getHearingId());

        if (!existingAllocations.isEmpty()) {
            final List<String> existingIds = existingAllocations.stream()
                    .map(AllocatedListing::getCourtScheduleId)
                    .toList();
            final List<CourtSchedule> existingSessions = new ArrayList<>(
                    courtScheduleRepository.getCourtSchedulesByIdList(existingIds));
            // getCourtSchedulesByIdList doesn't guarantee ordering; sort by date so the block's
            // earliest (first) day keys the same-start check below.
            existingSessions.sort(Comparator.comparing(CourtSchedule::getSessionDate));

            final LocalDate blockStart = existingSessions.isEmpty()
                    ? null
                    : existingSessions.get(0).getSessionDate();

            // An anchor pointing at a session the hearing does NOT currently hold is the caller
            // CHOOSING different sessions — the unallocated→allocated flow and the reschedule flow
            // both anchor on a NEW (final) session while keeping the start date. That is a MOVE,
            // never a resize: the resize's no-op would silently swallow the reallocation.
            final boolean anchorOutsideBlock = request.getCourtScheduleId() != null && !request.getCourtScheduleId().isBlank()
                    && !existingIds.contains(request.getCourtScheduleId());

            if (blockStart != null && blockStart.equals(request.getHearingDate()) && !anchorOutsideBlock) {
                final LocalDate requestedEnd = resolveRequestedEndDate(request);
                final int perDayMinutes = resolvePerDayMinutes(request, blockStart, requestedEnd);
                LOGGER.info("[CROWN-SAB] Multiday resize - hearingId: {}, existing block {}..{} ({} day(s)), requested end {} — extend/shrink in place, room {}, perDay {} mins",
                        Encode.forJava(request.getHearingId()), blockStart,
                        existingSessions.get(existingSessions.size() - 1).getSessionDate(),
                        existingSessions.size(), requestedEnd, Encode.forJava(request.getCourtRoomId()), perDayMinutes);
                final List<CourtSchedule> resized = extendMultidayHearingService.extend(
                        request.getHearingId(), blockStart, requestedEnd,
                        request.getDurationInMinutes(), request.getCourtRoomId(),
                        request.getEarliestHearingTime(), perDayMinutes);
                CourtScheduleRoomSanitiser.stripCourtRoomFromDraftSessions(resized);
                return new CrownSearchAndBookResponse(
                        request.getHearingId(), request.getCourtScheduleId(),
                        existingAllocations.get(0).getSource(), resized,
                        null, null, null, null, null, null, null, null);
            }

            return crownMultiDayMove(request, existingAllocations, existingSessions);
        }

        final int daysNeeded = crownDaysNeeded(request);
        final int perDay = perDayDuration(request.getDurationInMinutes(), daysNeeded);
        final List<CourtSchedule> sessions = (request.getCourtScheduleId() != null && !request.getCourtScheduleId().isBlank())
                ? bookConsecutiveSessions(
                        courtScheduleRepository.findConsecutiveSessions(request.getCourtScheduleId(), daysNeeded),
                        daysNeeded, request.getHearingId(), perDay)
                : bookConsecutiveSessions(
                        findNoAnchorCrownRun(request, daysNeeded, false),
                        daysNeeded, request.getHearingId(), perDay);
        CourtScheduleRoomSanitiser.stripCourtRoomFromDraftSessions(sessions);
        return new CrownSearchAndBookResponse(
                request.getHearingId(), null, null, sessions,
                null, null, null, null, null, null, null, null);
    }

    /**
     * SPRDT-1539: the consecutive-session candidates for a multi-day CROWN request without an anchor.
     * A request that names a courtroom is searched in that courtroom only ({@code finalSessionsOnly}
     * keeps an allocated block on FINAL sessions); without one, the whole centre is searched, as
     * before. The centre-wide search ignored the courtroom, so a no-anchor move could book the block
     * into any room of the centre, draft sessions included, with no error.
     */
    private List<CourtSchedule> findNoAnchorCrownRun(final CrownSearchAndBookRequest request, final int daysNeeded,
                                                     final boolean finalSessionsOnly) {
        if (request.getCourtRoomId() != null && !request.getCourtRoomId().isBlank()) {
            LOGGER.info("[CROWN-SAB] No-anchor search kept to courtroom {} - hearingId: {}, from {}, {} day(s), finalOnly: {}",
                    Encode.forJava(request.getCourtRoomId()), Encode.forJava(request.getHearingId()),
                    request.getHearingDate(), daysNeeded, finalSessionsOnly);
            return courtScheduleRepository.findConsecutiveDurationBasedSessionsInCourtRoom(
                    request.getCourtCentreId(), request.getHearingDate(), daysNeeded, request.getCourtRoomId(), finalSessionsOnly);
        }
        return courtScheduleRepository.findConsecutiveDurationBasedSessionsForCentre(
                request.getCourtCentreId(), request.getHearingDate(), daysNeeded);
    }

    /**
     * Multi-day MOVE: search + validate first, only release/book/tag once a run is confirmed.
     *
     * <p>SPRDT-1572: when no run qualifies, an edit of an ALLOCATED block that names a courtroom is
     * rejected with 422 NO_AVAILABILITY (the dates with no candidate session), the same answer the
     * same-start resize gives. The empty answer is kept for a room-less request (the SPRDT-1446
     * unallocation) and for a draft block (the unallocated-to-allocated flow).</p>
     */
    private CrownSearchAndBookResponse crownMultiDayMove(
            final CrownSearchAndBookRequest request, final List<AllocatedListing> existingAllocations,
            final List<CourtSchedule> existingSessions) {
        LOGGER.info("[CROWN-SAB] Multiday move - hearingId: {}, existing allocation(s): {}, new anchor: {}, room: {}",
                Encode.forJava(request.getHearingId()), existingAllocations.size(), Encode.forJava(request.getCourtScheduleId()),
                Encode.forJava(request.getCourtRoomId()));

        final int daysNeeded = crownDaysNeeded(request);
        final int perDay = perDayDuration(request.getDurationInMinutes(), daysNeeded);
        // No anchor and a named courtroom: the run stays in that courtroom, and an allocated block
        // only moves onto FINAL sessions, so a move never lands in another room or unallocates.
        final List<CourtSchedule> rawCandidates = (request.getCourtScheduleId() != null && !request.getCourtScheduleId().isBlank())
                ? courtScheduleRepository.findConsecutiveSessions(request.getCourtScheduleId(), daysNeeded)
                : findNoAnchorCrownRun(request, daysNeeded, isAllocatedBlockEdit(request, existingSessions));
        // A candidate day may be one the SAME hearing already occupies (e.g. anchoring the move on a
        // continuation day of its own existing block — the STE 00b7b8bd/072b7512 scenario). totalBooked
        // is a live SUM(al.duration) over allocated_listings, so until the old rows are released (below)
        // it still counts this hearing's own not-yet-freed minutes against the day's capacity. Reclaim
        // them here so the availability check sees the day as it will be immediately after release,
        // rather than rejecting a day the hearing already legitimately holds.
        reclaimHearingsOwnCapacity(rawCandidates, existingAllocations);
        final List<CourtSchedule> sessions = selectConsecutiveSessions(rawCandidates, daysNeeded, request.getHearingId(), perDay);

        if (sessions.isEmpty()) {
            if (isAllocatedBlockEdit(request, existingSessions)) {
                final List<LocalDate> unavailable =
                        datesWithoutCandidate(request.getHearingDate(), daysNeeded, rawCandidates);
                LOGGER.info("[CROWN-SAB] Multiday move - hearingId: {}, no qualifying run for an allocated block; existing allocation left intact, 422 NO_AVAILABILITY on {}",
                        Encode.forJava(request.getHearingId()), unavailable);
                throw new ExtendMultidayHearingException(NO_AVAILABILITY,
                        format("No consecutive sessions to move hearing %s onto; unavailable dates: %s",
                                request.getHearingId(), unavailable),
                        unavailable);
            }
            LOGGER.info("[CROWN-SAB] Multiday move - hearingId: {}, no qualifying run found; existing allocation left intact",
                    Encode.forJava(request.getHearingId()));
            return new CrownSearchAndBookResponse(
                    request.getHearingId(), null, null, Collections.emptyList(),
                    null, null, null, null, null, null, null, null);
        }

        // Release the prior allocation(s) only now that a new run is confirmed bookable — reuses
        // the existing release/payback logic (restores availability counters on the freed sessions)
        // rather than hand-rolling counter math.
        courtScheduleRepository.releaseOldAllocatedListings(request.getHearingId());
        // Stamp source=MOVE on every row AT PERSIST TIME (not via a find-then-update pass
        // afterward). A prior version called allocatedListingRepository.updateSourceByHearingId
        // after persistSessions, which re-queried allocated_listings for the hearing; that query
        // could race the just-persisted rows and update only some of them (observed live: only the
        // anchor row ended up source=MOVE, continuation rows stayed at persistSessions' default).
        // Passing the source straight into persistSessions makes every row correct in one write.
        persistSessions(sessions, request.getHearingId(), false, perDay, SOURCE_MOVE);
        CourtScheduleRoomSanitiser.stripCourtRoomFromDraftSessions(sessions);

        return new CrownSearchAndBookResponse(
                request.getHearingId(), null, SOURCE_MOVE, sessions,
                null, null, null, null, null, null, null, null);
    }

    /**
     * MAGS search-and-book, as on main (SPRDT-1539): one session per request through main's single-day
     * matcher, with {@code isPolice} overbooking. No anchor. The matcher releases the hearing's existing
     * bookings first, so a repeat request books again (there is no idempotent short-cut).
     * {@code durationInMinutes} is booked whole on that session and {@code endDate} is accepted and
     * ignored. This reverses the multi-day consecutive booking of SPRDT-1089 AC4/AC5.
     */
    public MagsSearchAndBookResponse magsSearchAndBook(final MagsSearchAndBookRequest request) {
        LOGGER.info("[MAGS-SAB] hearingId: {}, centre: {}, date: {}, endDate: {}, durationMins: {}, isPolice: {}",
                Encode.forJava(request.getHearingId()), Encode.forJava(request.getCourtCentreId()), request.getHearingDate(), request.getEndDate(),
                request.getDurationInMinutes(), request.getIsPolice());

        return new MagsSearchAndBookResponse(request.getHearingId(), magsSingleDaySearchAndBook(request));
    }

    /**
     * MAGS single-day search-and-book — restores the team/ccsph2 path. {@code searchBookHearingSlots}
     * runs the police/non-police matcher keyed on the courtCentreId <b>UUID</b> (court_house_id), with
     * the police relaxation cascade, then books the matched session by its courtScheduleId. Returns an
     * empty list (a clean "no availability") rather than throwing when nothing matches.
     */
    private List<CourtSchedule> magsSingleDaySearchAndBook(final MagsSearchAndBookRequest request) {
        final AllocatedSlot slot = new AllocatedSlot();
        slot.setHearingId(request.getHearingId());
        slot.setCourtCentreId(request.getCourtCentreId());
        slot.setCourtRoomUUId(request.getCourtRoomId());
        slot.setSessionDate(request.getHearingDate().toString());
        slot.setHearingStartTime(request.getHearingStartTime());
        slot.setHearingSessionDateSearchCutOff(request.getHearingSessionDateSearchCutOff());
        slot.setDuration(request.getDurationInMinutes());
        slot.setPolice(request.getIsPolice());

        final List<AllocatedSlot> slots = new ArrayList<>(List.of(slot));
        final boolean booked = courtScheduleRepository.searchBookHearingSlots(slots);
        if (!booked || slots.isEmpty()) {
            LOGGER.info("[MAGS-SAB] single-day: no session matched for hearingId {}", Encode.forJava(request.getHearingId()));
            return Collections.emptyList();
        }
        // Return the FULL booked session(s) (all fields incl. courtRoomId UUID + sessionStartTime) so the
        // caller can map the allocation; convertForOverbooking drops courtRoomId, so re-fetch by id here.
        final List<String> bookedScheduleIds = slots.stream()
                .map(AllocatedSlot::getCourtScheduleId)
                .filter(Objects::nonNull)
                .toList();
        return courtScheduleRepository.getCourtSchedulesByIdList(bookedScheduleIds);
    }

    /**
     * Move to past date, both jurisdictions - main's MAGISTRATES behaviour, restored (SPRDT-1447;
     * dropped by the 8de19ce main merge) and applied to CROWN too (SPRDT-1447 test findings). A CROWN
     * multi-day move never reaches here: CourtSchedulerApi rejects it (not supported). Expands [startDate, endDate] into sitting days (see {@link #sittingDays}) and books
     * the session on every day whose window contains the submitted start time-of-day, in the
     * requested room (any court_session, any day of the week). All sessions are resolved first, so if
     * any day has no matching session the whole move is rejected before anything is released or
     * booked; then the prior allocation is released (payback) and every day booked in one call.
     */
    @SuppressWarnings("java:S107")
    public List<BookedPastSession> moveHearingToPastDate(final String hearingId,
                                                         final String courtCentreId,
                                                         final String courtRoomId,
                                                         final LocalDate startDate,
                                                         final LocalDate endDate,
                                                         final String hearingStartTime,
                                                         final String hearingEndTime,
                                                         final String jurisdiction,
                                                         final int durationInMinutes) {
        final String effectiveJurisdiction = (jurisdiction == null || jurisdiction.isBlank())
                ? JURISDICTION_MAGISTRATES : jurisdiction.toUpperCase(Locale.ROOT);
        final LocalDate effectiveEndDate = endDate == null ? startDate : endDate;
        final List<LocalDate> sittingDays = sittingDays(startDate, effectiveEndDate);
        if (sittingDays.isEmpty()) {
            // only reachable when endDate is before startDate - an empty span has no day to book
            throw new MoveHearingToPastDateNoSessionException(
                    "No day between " + startDate + " and " + effectiveEndDate);
        }

        final List<uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule> sessions = new ArrayList<>();
        for (final LocalDate day : sittingDays) {
            sessions.add(findPastSession(courtCentreId, courtRoomId, day, hearingStartTime, effectiveJurisdiction));
        }

        final List<AllocatedSlot> slots = new ArrayList<>();
        for (int i = 0; i < sittingDays.size(); i++) {
            slots.add(buildAllocatedSlotForPastDateMove(hearingId, durationInMinutes,
                    sittingDays.get(i), hearingStartTime, sessions.get(i)));
        }

        // Only now that every day has a session: release the prior allocation (payback), then book.
        if (courtScheduleRepository.findAllocatedListingByHearingId(hearingId).isPresent()) {
            LOGGER.info("[MOVE-PAST] Releasing prior allocation - hearingId: {}", Encode.forJava(hearingId));
            courtScheduleRepository.releaseOldAllocatedListings(hearingId);
        }
        // What each day already holds, before this hearing is booked onto it: counted from
        // allocated_listings, not court_schedule's available_* counters, which bookings no longer
        // keep up to date.
        final Map<String, Integer> bookedBefore = bookedPerSession(sessions);
        final Result persistResult = courtScheduleRepository.saveBookedSlots(slots, false, false);
        if (!Boolean.TRUE.equals(persistResult.getSuccess())) {
            throw new MoveHearingToPastDateNoSessionException(
                    "Move hearing to past date failed to persist allocation for hearingId " + hearingId + ": " + persistResult.getMsg());
        }

        final List<BookedPastSession> responses = new ArrayList<>();
        for (int i = 0; i < sittingDays.size(); i++) {
            responses.add(toBookedPastSession(hearingId, durationInMinutes,
                    sittingDays.get(i), hearingStartTime, hearingEndTime, sessions.get(i),
                    bookedBefore.getOrDefault(sessions.get(i).getCourtScheduleId(), 0)));
        }
        return responses;
    }

    private uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule findPastSession(final String courtCentreId,
                                                                                    final String courtRoomId,
                                                                                    final LocalDate day,
                                                                                    final String hearingStartTime,
                                                                                    final String jurisdiction) {
        final LocalDateTime sessionStartDateTime = (hearingStartTime == null || hearingStartTime.isBlank())
                ? null : LocalDateTime.of(day, LocalTime.parse(hearingStartTime));
        return courtScheduleRepository
                .findSessionForMoveToPastDate(courtCentreId, courtRoomId, day, sessionStartDateTime, jurisdiction)
                .orElseThrow(() -> new MoveHearingToPastDateNoSessionException(
                        "No session available at courtCentreId=" + courtCentreId + " on " + day));
    }

    /**
     * Weekdays are always sitting days, and mid-span weekends in a mixed range stay skipped
     * (multi-day hearings do not sit over the weekend). A span containing no weekday at all - a
     * single Saturday/Sunday, or a Sat-Sun range - uses the requested days verbatim: weekend
     * sessions are real (e.g. magistrates remand courts sit Saturdays), so whether such a day is
     * bookable is the per-day session lookup's decision, not a calendar rule.
     */
    private static List<LocalDate> sittingDays(final LocalDate startDate, final LocalDate endDate) {
        final List<LocalDate> allDays = new ArrayList<>();
        final List<LocalDate> weekdays = new ArrayList<>();
        LocalDate cursor = startDate;
        while (!cursor.isAfter(endDate)) {
            allDays.add(cursor);
            final DayOfWeek dow = cursor.getDayOfWeek();
            if (dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY) {
                weekdays.add(cursor);
            }
            cursor = cursor.plusDays(1);
        }
        return weekdays.isEmpty() ? allDays : weekdays;
    }

    private static AllocatedSlot buildAllocatedSlotForPastDateMove(final String hearingId, final int durationInMinutes,
                                                                   final LocalDate day, final String hearingStartTime,
                                                                   final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session) {
        final AllocatedSlot slot = new AllocatedSlot();
        slot.setHearingId(hearingId);
        slot.setCourtScheduleId(session.getCourtScheduleId());
        slot.setOuCode(session.getOuCode());
        slot.setDuration(durationInMinutes);
        slot.setSessionDate(day.toString());
        slot.setSource(SOURCE_MOVE_TO_PAST_DATE);
        // Booked slot reflects the SUBMITTED start time-of-day on this day, not the session window.
        final String submittedStart = submittedIso(day, hearingStartTime);
        if (submittedStart != null) {
            slot.setHearingStartTime(submittedStart);
        } else if (session.getSessionStartTime() != null) {
            slot.setHearingStartTime(DateUtils.toIsoString(session.getSessionStartTime()));
        }
        return slot;
    }

    private Map<String, Integer> bookedPerSession(final List<uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule> sessions) {
        final Map<String, Integer> booked = new HashMap<>();
        allocatedListingRepository.getAllocatedListingsByCourtScheduleId(sessions.stream()
                        .map(uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule::getCourtScheduleId)
                        .distinct()
                        .toList())
                .forEach(total -> booked.put(total.getCourtScheduleId(), total.getTotalBooked() == null ? 0 : total.getTotalBooked()));
        return booked;
    }

    /**
     * @param booked what the session already held before this hearing: holds and listings counted
     *               for a slot-based session, their minutes summed for a duration-based one
     */
    private static BookedPastSession toBookedPastSession(final String hearingId, final int durationInMinutes,
                                                         final LocalDate day, final String hearingStartTime,
                                                         final String hearingEndTime, final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session,
                                                         final int booked) {
        final boolean overbooked = session.isSlotBased()
                ? session.getMaxSlots() != null && booked >= session.getMaxSlots()
                : session.getMaxDuration() != null && session.getMaxDuration() - booked < durationInMinutes;

        // sessionStartTime/sessionEndTime carry the SUBMITTED start/end time-of-day on this sitting
        // day (falling back to the court-schedule window only if a time-of-day was not supplied).
        final String submittedStart = submittedIso(day, hearingStartTime);
        final String submittedEnd = submittedIso(day, hearingEndTime);
        return new BookedPastSession(
                hearingId,
                session.getCourtScheduleId(),
                session.getCourtRoomId(),
                day.toString(),
                submittedStart != null ? submittedStart
                        : (session.getSessionStartTime() != null ? DateUtils.toIsoString(session.getSessionStartTime()) : null),
                submittedEnd != null ? submittedEnd
                        : (session.getSessionEndTime() != null ? DateUtils.toIsoString(session.getSessionEndTime()) : null),
                durationInMinutes,
                session.isDraft(),
                session.getBusinessType(),
                SOURCE_MOVE_TO_PAST_DATE,
                overbooked);
    }

    private static String submittedIso(final LocalDate day, final String timeOfDay) {
        if (timeOfDay == null || timeOfDay.isBlank()) {
            return null;
        }
        return DateUtils.toIsoString(LocalDateTime.of(day, LocalTime.parse(timeOfDay)));
    }

    /**
     * Change the court room/session for specific day(s) of an existing multi-day hearing, leaving
     * every day NOT submitted untouched.
     *
     * <p>Validates ALL requested days first: a day with no existing allocation throws {@link
     * NoAllocationOnDateException}; a day whose target session doesn't exist throws {@link
     * NoSessionAvailableException}. Either way NOTHING is released or booked — not even days earlier
     * in the request that were themselves valid. A target session that lacks capacity does NOT reject
     * (court-calendar always-assign rule, F1): the day is booked and the overbooking is logged
     * advisorily, since all court-calendar journeys are overbooking exempt (SPRDT-1224).</p>
     *
     * <p>A day whose requested {@code courtScheduleId} equals its CURRENT allocation is an
     * idempotent no-op: no release, no (re)booking, but the session is still included in the
     * response. Only the genuinely changed dates are released ({@link
     * CourtScheduleRepository#releaseAllocatedListingsForDates}), and each changed day is booked
     * with ITS OWN {@code durationInMinutes} — sessions are grouped by duration before calling
     * {@link #persistSessions}, since that shared helper applies one duration to every session it
     * is given and per-day durations may differ.</p>
     */
    @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops")
    // The computeIfAbsent suppliers below only run when a source/duration key is first seen -
    // each distinct bucket genuinely needs its own new collection, and cannot be hoisted.
    public ChangeCourtRoomForMultidayHearingResponse changeCourtRoomForMultidayHearing(
            final ChangeCourtRoomForMultidayHearingRequest request) {
        final String hearingId = request.getHearingId();
        LOGGER.info("[CHANGE-ROOM-MULTIDAY] hearingId: {}, requestedDays: {}",
                Encode.forJava(hearingId), request.getDays().size());

        final List<AllocatedListing> existingAllocations = allocatedListingRepository.findByHearingId(hearingId);
        final List<String> existingCourtScheduleIds = existingAllocations.stream()
                .map(AllocatedListing::getCourtScheduleId)
                .toList();
        final Map<String, LocalDate> existingSessionDateById = courtScheduleRepository
                .getCourtSchedulesByIdList(existingCourtScheduleIds).stream()
                .collect(Collectors.toMap(CourtSchedule::getCourtScheduleId, CourtSchedule::getSessionDate));
        final Map<LocalDate, AllocatedListing> existingByDate =
                mapAllocationsBySessionDate(existingAllocations, existingSessionDateById);

        final List<String> targetCourtScheduleIds = request.getDays().stream()
                .map(RequestedDay::getCourtScheduleId)
                .distinct()
                .toList();
        final Map<String, CourtSchedule> targetSessionById = courtScheduleRepository
                .getCourtSchedulesByIdList(targetCourtScheduleIds).stream()
                .collect(Collectors.toMap(CourtSchedule::getCourtScheduleId, session -> session));

        final List<CourtSchedule> allocatedSchedules = new ArrayList<>();
        final List<LocalDate> datesToRelease = new ArrayList<>();
        final Map<String, Map<Integer, List<CourtSchedule>>> toBookBySourceThenDuration = new LinkedHashMap<>();

        for (final RequestedDay day : request.getDays()) {
            final AllocatedListing current = existingByDate.get(day.getSessionDate());
            if (current == null) {
                throw new NoAllocationOnDateException(
                        "Hearing " + hearingId + " has no allocation on " + day.getSessionDate());
            }

            final CourtSchedule target = targetSessionById.get(day.getCourtScheduleId());
            if (target == null) {
                throw new NoSessionAvailableException("No session " + day.getCourtScheduleId()
                        + " found for hearing " + hearingId + " on " + day.getSessionDate());
            }

            final boolean isNoop = day.getCourtScheduleId().equals(current.getCourtScheduleId());

            allocatedSchedules.add(target);
            if (!isNoop) {
                final boolean overbooking = !target.getOverbookingAllowed()
                        && isFull(target, day.getDurationInMinutes());
                final String daySource = overbooking
                        ? SOURCE_MULTIDAY_COURTROOM_CHANGE : SOURCE_CHANGE_COURT_ROOM_MULTIDAY;
                datesToRelease.add(day.getSessionDate());
                toBookBySourceThenDuration
                        .computeIfAbsent(daySource, k -> new LinkedHashMap<>())
                        .computeIfAbsent(day.getDurationInMinutes(), k -> new ArrayList<>())
                        .add(target);
            }
        }

        if (!datesToRelease.isEmpty()) {
            courtScheduleRepository.releaseAllocatedListingsForDates(hearingId, datesToRelease);
            // Booking must NOT go through persistSessions' default saveBookedSlots call: that routes
            // to bookSlotsWithCourtScheduleId, which internally does its OWN hearing-wide release
            // (CourtScheduleRepository#releaseOldAllocatedListings) before booking. That would wipe
            // out the untouched days' allocations we just deliberately preserved above via the
            // date-scoped releaseAllocatedListingsForDates. Use the no-release booking variant instead.
            toBookBySourceThenDuration.forEach((source, byDuration) ->
                    byDuration.forEach((duration, sessions) ->
                            persistSessionsWithoutHearingRelease(sessions, hearingId, duration, source)));
        }

        return new ChangeCourtRoomForMultidayHearingResponse(
                hearingId, SOURCE_CHANGE_COURT_ROOM_MULTIDAY, allocatedSchedules);
    }

    /**
     * Key each allocation by its session date (resolved via {@code sessionDateById}); an allocation
     * whose courtScheduleId has no resolvable session is skipped rather than mapped to a null date.
     */
    private static boolean isFull(final CourtSchedule target, final int durationInMinutes) {
        if (Boolean.TRUE.equals(target.getSlotBased())) {
            return target.getAvailableSlots() == null || target.getAvailableSlots() <= 0;
        }
        return getEffectiveAvailableDuration(target) < durationInMinutes;
    }

    private static Map<LocalDate, AllocatedListing> mapAllocationsBySessionDate(
            final List<AllocatedListing> allocations, final Map<String, LocalDate> sessionDateById) {
        final Map<LocalDate, AllocatedListing> byDate = new HashMap<>();
        allocations.forEach(allocation -> {
            final LocalDate date = sessionDateById.get(allocation.getCourtScheduleId());
            if (date != null) {
                byDate.put(date, allocation);
            }
        });
        return byDate;
    }

    /** Map a single-day CROWN search-and-book request onto the existing fallback engine's request shape. */
    private static CrownFallbackRequest toCrownFallbackRequest(final CrownSearchAndBookRequest request) {
        return new CrownFallbackRequest()
                .hearingId(request.getHearingId())
                .courtCentreId(request.getCourtCentreId())
                .courtRoomId(request.getCourtRoomId())
                .hearingDate(request.getHearingDate())
                .earliestHearingTime(request.getEarliestHearingTime())
                .durationInMinutes(request.getDurationInMinutes())
                .source(request.getSource())
                .ouCode(request.getOuCode())
                .courtCentreName(request.getCourtCentreName())
                .courtRoomName(request.getCourtRoomName());
    }

    /** Multi-day when duration exceeds one court day OR an explicit date range is supplied (ADR-003 Option B). */
    private static boolean isMultiDay(final int durationInMinutes, final LocalDate startDate, final LocalDate endDate) {
        final boolean dateRange = endDate != null && startDate != null && endDate.isAfter(startDate);
        return durationInMinutes > MINUTES_IN_DAY || dateRange;
    }

    /**
     * Days needed for a span. Prefer the date-range count when an endDate is present (inclusive, calendar
     * days); otherwise {@code ceil(durationInMinutes / 360)}, with a floor of 1 (ADR-003 Option B).
     */
    private static int daysNeeded(final int durationInMinutes, final LocalDate startDate, final LocalDate endDate) {
        if (endDate != null && startDate != null && endDate.isAfter(startDate)) {
            return (int) (ChronoUnit.DAYS.between(startDate, endDate) + 1);
        }
        final int byDuration = (int) Math.ceil(durationInMinutes / (double) MINUTES_IN_DAY);
        return Math.max(byDuration, 1);
    }

    /**
     * CROWN fresh-booking / move day count: DURATION-derived whenever a duration is supplied —
     * update-hearing-for-listing sends both duration AND endDate, and the endDate window may be
     * deliberately wider than the block (non-sitting days live inside it), so expanding it into
     * calendar days would over-book. The date-range form (endDate, no duration — AC6) keeps its
     * date-derived expansion. The endDate itself only shapes the same-start RESIZE decision.
     */
    private static int crownDaysNeeded(final CrownSearchAndBookRequest request) {
        if (request.getDurationInMinutes() > 0) {
            return daysNeeded(request.getDurationInMinutes(), request.getHearingDate(), null);
        }
        return daysNeeded(request.getDurationInMinutes(), request.getHearingDate(), request.getEndDate());
    }

    /**
     * SPRDT-1572: a Court Calendar edit of an ALLOCATED hearing (every booked session is FINAL) that
     * names a courtroom. For such an edit an empty answer is harmful: listing reads it as "no
     * sessions", writes one room-less draft day carrying the whole block's minutes and leaves this
     * service's booking in place, so the two contexts disagree.
     */
    private static boolean isAllocatedBlockEdit(final CrownSearchAndBookRequest request,
                                                final List<CourtSchedule> existingSessions) {
        return request.getCourtRoomId() != null && !request.getCourtRoomId().isBlank()
                && !existingSessions.isEmpty()
                && existingSessions.stream().noneMatch(cs -> Boolean.TRUE.equals(cs.getDraft()));
    }

    /**
     * The requested window's business days that have no candidate session (the candidates already
     * carry the anchor's room, business type and draft state); the whole window when every day had a
     * candidate but no run qualified.
     */
    private static List<LocalDate> datesWithoutCandidate(final LocalDate start, final int daysNeeded,
                                                         final List<CourtSchedule> candidates) {
        final List<LocalDate> window = new ArrayList<>(daysNeeded);
        LocalDate day = start;
        for (int i = 0; i < daysNeeded && day != null; i++) {
            window.add(day);
            day = SessionAvailability.getNextBusinessDay(day);
        }
        final Set<LocalDate> candidateDates = candidates == null ? Set.of() : candidates.stream()
                .map(CourtSchedule::getSessionDate)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        final List<LocalDate> missing = window.stream().filter(d -> !candidateDates.contains(d)).toList();
        return missing.isEmpty() ? window : missing;
    }

    /**
     * Per-day minutes for a resize's tail days: the requested TOTAL spread over the requested
     * window's business days. The suites (and some rotas) run sessions far smaller than the
     * 360-minute default court day, so hardcoding FULL_DAY minutes would fail availability on
     * sessions that can perfectly well take their share.
     */
    private static int resolvePerDayMinutes(final CrownSearchAndBookRequest request,
                                            final LocalDate start, final LocalDate endInclusive) {
        int businessDays = 1;
        LocalDate cursor = start;
        while (cursor.isBefore(endInclusive)) {
            cursor = SessionAvailability.getNextBusinessDay(cursor);
            businessDays++;
        }
        return perDayDuration(request.getDurationInMinutes(), businessDays);
    }

    /**
     * The end date a resize (extend/shrink) targets: the request's own endDate when supplied,
     * otherwise derived from the requested duration laid out over consecutive BUSINESS days from
     * the start date (matching how a fresh multi-day booking expands a duration into days).
     */
    private static LocalDate resolveRequestedEndDate(final CrownSearchAndBookRequest request) {
        if (request.getEndDate() != null) {
            return request.getEndDate();
        }
        final int days = daysNeeded(request.getDurationInMinutes(), request.getHearingDate(), null);
        LocalDate end = request.getHearingDate();
        for (int i = 1; i < days; i++) {
            end = SessionAvailability.getNextBusinessDay(end);
        }
        return end;
    }

    /**
     * Select a valid consecutive run (dedupe, length, consecutive business days). Delegates to
     * {@link ConsecutiveSessionSelector} — extracted so this booking path and {@link
     * ReservationService}'s reservation path resolve the SAME run for the SAME anchor. Does NOT
     * persist — callers persist separately so a release-then-book sequence can be ordered safely.
     *
     * <p>Court-calendar rule (F1): a lack of session capacity must NEVER block the assignment —
     * hearings are placed even when a day is full and {@code is_overbooking_allowed=false}. See
     * {@link ConsecutiveSessionSelector#selectConsecutiveSessions} for the full rule; only
     * STRUCTURAL failures (not enough session days, non-consecutive dates) reject the run.</p>
     */
    private List<CourtSchedule> selectConsecutiveSessions(
            final List<CourtSchedule> rawCandidates, final int daysNeeded, final String hearingId,
            final int perDayMinutes) {
        return ConsecutiveSessionSelector.selectConsecutiveSessions(rawCandidates, daysNeeded, hearingId, perDayMinutes);
    }

    /**
     * Subtract each candidate's own not-yet-released contribution (from {@code existingAllocations})
     * out of its {@code totalBooked}, in place. {@code totalBooked} is a live aggregate over
     * allocated_listings, so a day the hearing itself already occupies still counts as fully consumed
     * until the release actually runs; without this the availability check in {@link
     * #selectConsecutiveSessions} would reject a MOVE that re-anchors onto one of the hearing's own
     * current days (they show 0 minutes available even though those minutes are about to be freed).
     */
    private static void reclaimHearingsOwnCapacity(
            final List<CourtSchedule> candidates, final List<AllocatedListing> existingAllocations) {
        if (CollectionUtils.isEmpty(candidates) || CollectionUtils.isEmpty(existingAllocations)) {
            return;
        }
        final Map<String, Integer> ownDurationByCourtScheduleId = existingAllocations.stream()
                .filter(allocation -> allocation.getDuration() != null)
                .collect(Collectors.toMap(AllocatedListing::getCourtScheduleId, AllocatedListing::getDuration, Integer::sum));
        candidates.forEach(session -> {
            final Integer ownDuration = ownDurationByCourtScheduleId.get(session.getCourtScheduleId());
            if (ownDuration != null && ownDuration > 0 && session.getTotalBooked() != null) {
                session.setTotalBooked(Math.max(0, session.getTotalBooked() - ownDuration));
            }
        });
    }

    /** Select a consecutive run and book it. Empty list => not bookable; throws on a persist failure. */
    private List<CourtSchedule> bookConsecutiveSessions(
            final List<CourtSchedule> rawCandidates, final int daysNeeded, final String hearingId,
            final int perDayDuration) {
        final List<CourtSchedule> sessions = selectConsecutiveSessions(rawCandidates, daysNeeded, hearingId, perDayDuration);
        if (!sessions.isEmpty()) {
            persistSessions(sessions, hearingId, false, perDayDuration, SOURCE_NONPOLICE);
        }
        return sessions;
    }


    /**
     * Per-day duration written to each booked slot: the request total split across the booked days
     * ({@code total/days}), or one full court day when no total is supplied (the date-range form).
     * Delegates to {@link ConsecutiveSessionSelector#perDayDuration} — the identical arithmetic
     * {@link ReservationService} uses to expand a Crown multi-day reservation.
     */
    private static int perDayDuration(final int totalDurationInMinutes, final int daysNeeded) {
        return ConsecutiveSessionSelector.perDayDuration(totalDurationInMinutes, daysNeeded);
    }

    /**
     * Persist booked slots for a hearing, stamping {@code source} on each row AT PERSIST TIME (rather
     * than via a separate find-then-update pass afterward, which can race a just-persisted row and
     * miss it — see {@link #crownMultiDayMove}). Throws {@link SlotsBookException} on a persist
     * failure so an infrastructure error surfaces rather than being swallowed as an empty (apparently
     * "no slot") result.
     */
    private void persistSessions(final List<CourtSchedule> sessions, final String hearingId,
                                 final boolean isPolice, final int perDayDuration, final String source) {
        final List<AllocatedSlot> slots = buildSlotsForBooking(sessions, hearingId, perDayDuration, source);
        final Result result = courtScheduleRepository.saveBookedSlots(new ArrayList<>(slots), false, isPolice);
        throwIfPersistFailed(result, hearingId);
    }

    /**
     * Sibling of {@link #persistSessions(List, String, boolean, int, String)} that books via
     * {@link CourtScheduleRepository}'s no-release variant (releaseExistingHearingAllocations=false),
     * so bookSlotsWithCourtScheduleId's internal hearing-wide release is skipped. For callers (e.g.
     * {@link #changeCourtRoomForMultidayHearing}) that have already scoped their own release to a
     * subset of the hearing's dates and must leave the remaining days' allocations untouched.
     */
    private void persistSessionsWithoutHearingRelease(final List<CourtSchedule> sessions, final String hearingId,
                                                       final int perDayDuration, final String source) {
        final List<AllocatedSlot> slots = buildSlotsForBooking(sessions, hearingId, perDayDuration, source);
        final Result result = courtScheduleRepository.saveBookedSlots(new ArrayList<>(slots), false, false, false);
        throwIfPersistFailed(result, hearingId);
    }

    private static List<AllocatedSlot> buildSlotsForBooking(final List<CourtSchedule> sessions, final String hearingId,
                                                             final int perDayDuration, final String source) {
        return sessions.stream()
                .map(session -> {
                    final AllocatedSlot slot = new AllocatedSlot();
                    slot.setCourtScheduleId(session.getCourtScheduleId());
                    slot.setHearingId(hearingId);
                    slot.setDuration(perDayDuration);
                    slot.setSlotBased(Boolean.TRUE.equals(session.getSlotBased()));
                    if (session.getSessionDate() != null) {
                        slot.setSessionDate(session.getSessionDate().toString());
                    }
                    slot.setOuCode(session.getOuCode());
                    slot.setCourtRoom(session.getCourtRoomName());
                    slot.setCourtRoomUUId(session.getCourtRoomId());
                    slot.setSource(source);
                    if (session.getSessionStartTime() != null) {
                        slot.setHearingStartTime(DateUtils.toIsoString(session.getSessionStartTime()));
                    }
                    return slot;
                })
                .toList();
    }

    private static void throwIfPersistFailed(final Result result, final String hearingId) {
        if (!Boolean.TRUE.equals(result.getSuccess())) {
            LOGGER.warn("[BOOKING] persist failed - hearingId: {}, reason: {}", Encode.forJava(hearingId), result.getMsg());
            throw new SlotsBookException(
                    "Failed to persist booking for hearingId " + hearingId + ": " + result.getMsg());
        }
    }

    /** Delegates to {@link ConsecutiveSessionSelector#areConsecutiveBusinessDays} — kept here (same
     * signature) purely so existing callers/tests of this class are unaffected by the extraction. */
    /* package */ static boolean areConsecutiveBusinessDays(final List<CourtSchedule> sessions,
                                              final String hearingId) {
        return ConsecutiveSessionSelector.areConsecutiveBusinessDays(sessions, hearingId);
    }

    /** Delegates to {@link ConsecutiveSessionSelector#dedupeByDatePreferringBookable}. */
    /* package */ static List<CourtSchedule> dedupeByDatePreferringBookable(
            final List<CourtSchedule> sessions,
            final int requiredPerDayMinutes) {
        return ConsecutiveSessionSelector.dedupeByDatePreferringBookable(sessions, requiredPerDayMinutes);
    }

    /** Delegates to {@link ConsecutiveSessionSelector#getEffectiveAvailableDuration}. */
    /* package */ static int getEffectiveAvailableDuration(final CourtSchedule cs) {
        return ConsecutiveSessionSelector.getEffectiveAvailableDuration(cs);
    }

    private boolean isCourtScheduleIdsMatching(final List<String> slotsCourtScheduleIdList, final List<String> provisionalBookingCourtScheduleIdList) {
        Collections.sort(provisionalBookingCourtScheduleIdList);

        return slotsCourtScheduleIdList.equals(provisionalBookingCourtScheduleIdList);
    }

    private boolean isBookingBasedSlot(final List<AllocatedSlot> slots) {
        return slots.stream()
                .anyMatch(slot -> Objects.nonNull(slot.getBookingId()));
    }
}
