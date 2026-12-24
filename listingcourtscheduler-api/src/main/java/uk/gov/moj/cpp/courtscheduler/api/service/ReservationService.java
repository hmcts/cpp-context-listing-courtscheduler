package uk.gov.moj.cpp.courtscheduler.api.service;

import uk.gov.moj.cpp.courtscheduler.api.validator.ValidationException;
import uk.gov.moj.cpp.courtscheduler.common.service.SessionsService;
import uk.gov.moj.cpp.courtscheduler.openapi.model.AllocatedSlot;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtSchedule;
import uk.gov.moj.cpp.courtscheduler.openapi.model.CourtschedulerCreateUnconfirmedBookingsBulk;
import uk.gov.moj.cpp.courtscheduler.openapi.model.ProvisionalSlot;
import uk.gov.moj.cpp.courtscheduler.openapi.model.Result;
import uk.gov.moj.cpp.courtscheduler.exception.ConfirmedBookingExistsException;
import uk.gov.moj.cpp.courtscheduler.exception.NoCapacityException;
import uk.gov.moj.cpp.courtscheduler.exception.NoSessionAvailableException;
import uk.gov.moj.cpp.courtscheduler.persist.entity.AllocatedListing;
import uk.gov.moj.cpp.courtscheduler.persist.entity.BookingState;
import uk.gov.moj.cpp.courtscheduler.persist.entity.BookingLog;
import uk.gov.moj.cpp.courtscheduler.persist.entity.BulkReservationRequest;
import uk.gov.moj.cpp.courtscheduler.repository.AllocatedListingRepository;
import uk.gov.moj.cpp.courtscheduler.repository.BookingLogRepository;
import uk.gov.moj.cpp.courtscheduler.repository.BulkReservationRequestRepository;
import uk.gov.moj.cpp.courtscheduler.repository.CourtScheduleRepository;
import uk.gov.moj.cpp.courtscheduler.domain.utils.DateUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import jakarta.inject.Inject;
import jakarta.json.Json;

import org.apache.commons.lang3.StringUtils;
import org.owasp.encoder.Encode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates capacity-holding, expiring reservations. A reservation is an ordinary
 * allocated_listings row written through the same pipeline as a real booking — so it counts
 * against the session's capacity, which is counted from allocated_listings — but stamped with
 * expires_at so the nightly purge sweeps it if the result is never shared.
 *
 * <p>The row's hearing_id is the bookingId. That is load-bearing in two directions.
 * saveBookedSlots begins with a hearing-wide releaseOldAllocatedListings(hearing_id), so when a
 * clerk re-picks under the same bookingId, the previous pick's rows are released before the new
 * ones are taken — which is exactly how a re-pick gives back the session it abandons, with no
 * separate release call. Two different next-hearings can never collide on one id: each
 * NHCC/NHMC result line mints its own bookingReference and carries it in its own prompt.
 *
 * <p><b>Why one call per booking, not one per slot.</b> Because every slot of a booking shares
 * the minted bookingId as its hearing_id, calling {@code saveBookedSlots} once per slot makes
 * each call release the previous slots of the <em>same</em> booking — a three-day pick would end
 * up holding only its last day. {@link #reserveAll} therefore builds every {@link AllocatedSlot}
 * first and hands the whole list to a single {@code saveBookedSlots}: the hearing-wide release
 * fires once, before anything of this booking exists. That makes all-or-nothing structural rather
 * than only transactional. This is exactly as true of a Crown multi-day run's per-day rows as it
 * is of an ordinary pick — {@link #expandCrownMultiDay} builds every day's {@link AllocatedSlot}
 * up front and none of them are persisted until the single {@code saveBookedSlots} call below.
 *
 * <p><b>Capacity is enforced here, on reserve — except for a Crown multi-day run.</b> Before the
 * reserve-a-slot feature, overbooking was prevented at share time, by the results UI's own call to
 * {@code validateSessionAvailability} (reaching {@link SessionsService#validateSessionAvailabilityListMode}).
 * That UI call was later replaced by a hold-expiry check that says nothing about capacity, so
 * nothing enforced it any more. {@link #reserveAll} now calls {@code validateSessionAvailabilityListMode}
 * itself — the same shared rule, not a copy, so {@code isOverbookingAllowed} keeps working exactly
 * as it did at share time — and does so before any {@link AllocatedSlot} is built or {@code
 * saveBookedSlots} is called, so a rejection never leaves a row behind.
 *
 * <p>A Crown multi-day pick (a duration-based session whose requested duration exceeds one court
 * day) is the one exception: {@link #expandCrownMultiDay} resolves the whole run up front via
 * {@link ConsecutiveSessionSelector} — the SAME selector {@code SlotsUpdateService} uses at share
 * time — and that selector's court-calendar rule (F1) never rejects for lack of capacity, only for
 * a structural failure (too few session days, or non-consecutive dates). Reserving must not be
 * stricter than sharing, so the ordinary per-session capacity gate below is skipped for the days
 * a Crown multi-day run resolves to; {@link SessionsService#validateSessionAvailabilityListMode}'s
 * own separate capacity refusal keeps applying, unchanged, to slot-based and single-day picks.
 */
@Service
public class ReservationService {

    public static final String SOURCE_RESERVE_UNCONFIRMED_SLOT = "RESERVE_UNCONFIRMED_SLOT";

    private static final Logger LOGGER = LoggerFactory.getLogger(ReservationService.class);

    private static final String ERROR_MESSAGE = "errorMessage";
    private static final String JURISDICTION_CROWN = "CROWN";
    private static final int MINUTES_IN_DAY = 360;
    // CRA-468: a bulk request's claim row is touched exactly once by the grant or the release.
    private static final int ONE_ROW = 1;
    // CRA-468: prefix of the bulk path's failure messages.
    private static final String BULK_REQUEST = "Bulk request ";

    @Inject
    private CourtScheduleRepository courtScheduleRepository;

    @Inject
    private AllocatedListingRepository allocatedListingRepository;

    @Inject
    private SessionsService sessionsService;

    @Inject
    private BookingLogRepository bookingLogRepository;

    // CRA-468: the idempotency record of POST /unconfirmedBookings/bulk.
    @Inject
    private BulkReservationRequestRepository bulkReservationRequestRepository;

    /**
     * Reserves {@code requestedSlots} and returns the booking id they are held under (LPT-2592).
     *
     * <p>The UI always sends the booking id its result line already carries, and this decides
     * whether that id may be kept. It is kept only while every row under it is still an
     * unconfirmed hold: {@link #reserveAll} then releases the abandoned session and takes the new
     * one under the same id, in one transaction. Anything else gets a fresh id instead:
     *
     * <ul>
     *   <li>confirmed, wholly or partly - it is a real listing, and {@link #reserveAll} would
     *       refuse it;</li>
     *   <li>no rows left - released or expired. A share that merged it away may have left
     *       progression holding it against its old session, and progression never re-asks about
     *       an id it has seen, so reusing it would list the re-picked hearing at the old session
     *       and strand the new hold;</li>
     *   <li>none sent - a first pick.</li>
     * </ul>
     *
     * <p>Decided inside the same transaction as the reservation, so the booking cannot change
     * state between the check and the write.
     */
    @Transactional
    public String reserveAllUnderBooking(final String requestedBookingId, final List<ProvisionalSlot> requestedSlots) {
        final String bookingId = isStillOnlyUnconfirmedHolds(requestedBookingId)
                ? requestedBookingId
                : UUID.randomUUID().toString();
        if (bookingId.equals(requestedBookingId)) {
            LOGGER.info("Re-pick keeps booking {}: it is still an unconfirmed hold", Encode.forJava(bookingId));
        } else if (StringUtils.isNotBlank(requestedBookingId)) {
            LOGGER.info("Booking {} is confirmed or no longer held, so this pick is booked as {}",
                    Encode.forJava(requestedBookingId), Encode.forJava(bookingId));
        }
        reserveAll(bookingId, requestedSlots);
        return bookingId;
    }

    private boolean isStillOnlyUnconfirmedHolds(final String bookingId) {
        if (StringUtils.isBlank(bookingId)) {
            return false;
        }
        final List<AllocatedListing> rows = allocatedListingRepository.findByBookingId(bookingId);
        return !rows.isEmpty() && rows.stream().allMatch(row -> row.getExpiresAt() != null);
    }

    /**
     * Single-slot entry point, kept for callers that hold exactly one session. Delegates to
     * {@link #reserveAll} so both paths share the guard, the stamping and the single
     * {@code saveBookedSlots} call.
     */
    @Transactional
    public AllocatedSlot reserve(final String sessionId,
                                 final String bookingId,
                                 final String hearingStartTime,
                                 final Integer duration) {
        return reserveAll(bookingId, List.of(new ProvisionalSlot()
                .courtScheduleId(sessionId)
                .hearingStartTime(hearingStartTime)
                .duration(duration))).get(0);
    }

    /**
     * Reserves every requested session under one bookingId, atomically. When the bookingId is
     * one the caller already holds a reservation under (a clerk re-picking a different session
     * for the same draft), the pipeline's own hearing-wide release — {@code saveBookedSlots}
     * opens with {@code releaseOldAllocatedListings(hearing_id)}, and a reservation's hearing_id
     * is its bookingId — gives back the abandoned pick's capacity before these new slots are
     * taken, in the same transaction. No separate release call is needed or made here.
     *
     * <p>Each slot still derives {@code slotBased} from its own session and is individually
     * stamped with {@code expires_at = today (UTC)} and {@code source = RESERVE_UNCONFIRMED_SLOT}.
     *
     * <p>A requested slot that is a Crown multi-day pick (see {@link #expandCrownMultiDay}) is
     * expanded here, before any slot is persisted, into one {@link AllocatedSlot} per day of the
     * run — still added to the SAME {@code slots} list, so the whole booking (single-day picks,
     * slot-based picks and every day of a Crown multi-day run alike) still goes over in the one
     * {@code saveBookedSlots} call below.
     */
    @Transactional
    public List<AllocatedSlot> reserveAll(final String bookingId, final List<ProvisionalSlot> requestedSlots) {

        lockRequestedSessions(requestedSlots);
        final Set<String> ownHeldCourtScheduleIds = guardAgainstConfirmedAllocation(bookingId);

        final List<AllocatedSlot> slots = new ArrayList<>();
        for (final ProvisionalSlot requested : requestedSlots) {
            final Optional<List<AllocatedSlot>> crownMultiDayRun = expandCrownMultiDay(bookingId, requested);
            if (crownMultiDayRun.isPresent()) {
                slots.addAll(crownMultiDayRun.get());
            } else {
                slots.add(toReservedSlot(bookingId, requested, ownHeldCourtScheduleIds));
            }
        }

        // The re-pick wipe. This used to come for free: a reservation's hearing_id WAS the
        // bookingId, so saveBookedSlots' own hearing-wide release covered it. Reservations now
        // live in booking_id and leave hearing_id null, so that release no longer sees them and
        // this call takes its place - explicitly, before anything of the new pick is written, so
        // a re-pick still gives back the session it abandons in the same transaction.
        //
        // It releases only unconfirmed rows (see releaseReservationsForBooking), so a bookingId
        // whose earlier pick was already shared keeps its confirmed listing untouched.
        bookingLogRepository.record(BookingState.REPICK_RELEASED, courtScheduleRepository.releaseReservationsForBooking(bookingId));

        // releaseExistingHearingAllocations = false: there is no hearing_id on these rows to
        // release by, and the booking-scoped release above has already run.
        final Result result = courtScheduleRepository.saveBookedSlots(slots, false, false, false);
        if (!Boolean.TRUE.equals(result.getSuccess())) {
            throw new NoCapacityException(
                    "Could not reserve sessions for booking " + bookingId + ": " + result.getMsg());
        }
        bookingLogRepository.record(BookingState.RESERVED, allocatedListingRepository.findUnconfirmedByBookingIds(List.of(bookingId)));
        return slots;
    }

    /**
     * Re-reserves a booking the nightly purge removed, under the SAME booking id, onto the session
     * rows its expiry recorded (LPT-2611). Used by the pre-share check, so the result line's
     * bookingReference stays valid and nothing downstream changes.
     *
     * <p>Only a booking whose latest booking-log event is {@code EXPIRED} qualifies: a release,
     * a confirmation or an earlier re-book after it means the booking is not simply lapsed, and a
     * booking the clerk dropped must never come back. Nor does one whose session has already
     * started (UTC date before today).
     *
     * <p>The re-book goes through {@link #reserveAll}, so it gets exactly a pick's rules: the
     * session must still be active, capacity is counted from allocated_listings with
     * {@code isOverbookingAllowed} honoured, and a confirmed booking is never reserved over. Each
     * remembered row is one session day (a Crown run's rows are per day, within one court day), so
     * every day is checked on its own session. All or nothing: the rows go in one call.
     *
     * <p>Its own transaction, and refusals are thrown rather than caught here, so that whatever
     * the attempt wrote is rolled back by this method's boundary; the caller decides what the
     * booking's status is after a refusal.
     *
     * @return true when re-booked; false when the booking does not qualify
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean rebookExpired(final String bookingId) {
        final List<BookingLog> expired = bookingLogRepository.findLatestEvent(bookingId);
        if (expired.isEmpty() || expired.stream().anyMatch(row -> row.getState() != BookingState.EXPIRED)) {
            return false;
        }
        final LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (expired.stream().anyMatch(row -> row.getHearingStartTime() == null
                || LocalDate.ofInstant(row.getHearingStartTime(), ZoneOffset.UTC).isBefore(today))) {
            LOGGER.info("Booking {} expired on a session that has already happened; not re-booked", Encode.forJava(bookingId));
            return false;
        }

        reserveAll(bookingId, expired.stream()
                .map(row -> new ProvisionalSlot()
                        .courtScheduleId(row.getCourtScheduleId())
                        .hearingStartTime(asRequestedStartTime(row.getHearingStartTime()))
                        .duration(row.getDuration()))
                .toList());
        bookingLogRepository.record(BookingState.REBOOKED, allocatedListingRepository.findUnconfirmedByBookingIds(List.of(bookingId)));
        LOGGER.info("Re-booked expired booking {} onto {} session row(s)", Encode.forJava(bookingId), expired.size());
        return true;
    }

    /**
     * The start-time string a pick would have sent for {@code instant}. saveAllocatedListing reads
     * it with {@link DateUtils#toExactTimestamp}, which keeps the wall-clock time and drops the
     * offset before reading it in the JVM zone; this is the inverse, so the row comes back at the
     * same instant.
     */
    private static String asRequestedStartTime(final Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneId.systemDefault()).atOffset(ZoneOffset.UTC).toString();
    }

    /**
     * Releases every UNCONFIRMED hold taken under each of {@code bookingIds}, restoring the
     * sessions' capacity, all in one transaction ({@code POST /unconfirmedBooking/release}).
     *
     * <p>Exists so a caller can give back a hold it no longer wants without waiting for the
     * nightly purge: hearing calls it when a draft result is saved without the next hearing it had
     * picked, and progression is to call it to release surplus holds. Neither knows, or should be
     * able to affect, anything but the holds it took.
     *
     * <p>Unconfirmed-only by construction: one query selects the rows of all these bookings
     * WHERE {@code expires_at IS NOT NULL}. A confirmed listing grown from the same booking keeps
     * its booking_id but has no expiry, so it is never selected. This must never use
     * {@code releaseOldAllocatedListings}: that is keyed on hearing_id and removes confirmed
     * listings, so a booking release routed through it could unlist a real hearing.
     *
     * <p>Unknown ids are no-ops and a repeated id is released once, so the call is idempotent.
     */
    @Transactional
    public void releaseUnconfirmedBookings(final List<String> bookingIds, final BookingState state) {
        final int released = courtScheduleRepository.releaseUnconfirmedReservations(new LinkedHashSet<>(bookingIds), state);
        LOGGER.info("released {} unconfirmed hold(s) for {} booking id(s) as {}", released, bookingIds.size(), state);
    }

    /**
     * Expands a Crown multi-day pick (a duration-based session whose requested duration exceeds
     * one court day) into the full consecutive run, resolving it the same way the share path does
     * — {@code findConsecutiveSessions} from the anchor, then {@link ConsecutiveSessionSelector}
     * with {@code perDayDuration(total, daysNeeded)} as the per-day minutes — so pick and share
     * can never disagree about which run this booking holds.
     *
     * <p>Not a Crown multi-day pick (no duration, duration at or under one court day, or the
     * anchor session's jurisdiction is not CROWN) returns empty and {@link #reserveAll} falls back
     * to the ordinary single-session {@link #toReservedSlot}. Non-Crown and single-day requests
     * are therefore completely unaffected by this method.
     *
     * <p>{@code daysNeeded} is derived by the identical {@code duration / 360} arithmetic
     * {@code SlotsUpdateService#crownDaysNeeded} and {@code SessionsService#validateListModeMultiDay}
     * both use — not a different rule.
     *
     * @throws NoCapacityException only for a STRUCTURAL failure (too few session days, or
     *         non-consecutive dates) — the selector's F1 court-calendar rule means a full day
     *         never causes this; capacity is never a reason to refuse a Crown multi-day run.
     */
    private Optional<List<AllocatedSlot>> expandCrownMultiDay(final String bookingId, final ProvisionalSlot requested) {
        final Integer duration = requested.getDuration();
        if (duration == null || duration <= MINUTES_IN_DAY) {
            return Optional.empty();
        }

        final String anchorId = requested.getCourtScheduleId();
        final CourtSchedule anchor = courtScheduleRepository.getCourtSchedulesByIdList(List.of(anchorId)).stream()
                .filter(cs -> Boolean.TRUE.equals(cs.getActive()))
                .findFirst()
                .orElseThrow(() -> new NoSessionAvailableException("No session found for sessionId " + anchorId));

        // The 360-arithmetic multi-day rule only ever applies to duration-based sessions —
        // SessionsService#validateSessionAvailabilityListMode branches to its slot-based validator
        // before it ever reaches validateListModeDurationBased/validateListModeMultiDay, so a
        // slot-based anchor is never a Crown multi-day pick, whatever duration happens to be sent.
        if (Boolean.TRUE.equals(anchor.getSlotBased()) || !JURISDICTION_CROWN.equalsIgnoreCase(anchor.getJurisdiction())) {
            return Optional.empty();
        }

        final int daysNeeded = Math.max((int) Math.ceil(duration / (double) MINUTES_IN_DAY), 1);
        final int perDay = ConsecutiveSessionSelector.perDayDuration(duration, daysNeeded);
        final List<CourtSchedule> candidates = courtScheduleRepository.findConsecutiveSessions(anchorId, daysNeeded);
        final List<CourtSchedule> sessions =
                ConsecutiveSessionSelector.selectConsecutiveSessions(candidates, daysNeeded, bookingId, perDay);

        if (sessions.isEmpty()) {
            throw new NoCapacityException("Could not resolve a " + daysNeeded
                    + "-day consecutive run for booking " + bookingId + " anchored at session " + anchorId);
        }

        return Optional.of(sessions.stream()
                .map(session -> toReservedSlotForCrownMultiDayRun(bookingId, session, perDay))
                .toList());
    }

    /**
     * Builds one already-selected Crown multi-day day into an {@link AllocatedSlot}, stamped the
     * same way {@link #toReservedSlot} stamps every reservation ({@code expires_at}, {@code source
     * = RESERVE_UNCONFIRMED_SLOT}) — but WITHOUT that method's per-session capacity gate: {@code
     * expandCrownMultiDay}'s {@link ConsecutiveSessionSelector} call has already resolved this
     * session under the F1 court-calendar rule (never reject for capacity), so re-running the
     * ordinary capacity check here would make reserving stricter than sharing.
     */
    private AllocatedSlot toReservedSlotForCrownMultiDayRun(final String bookingId, final CourtSchedule session,
                                                            final int perDayMinutes) {
        final AllocatedSlot slot = new AllocatedSlot();
        slot.setCourtScheduleId(session.getCourtScheduleId());
        // booking_id, not hearing_id: this row holds no hearing yet. hearing_id stays null until
        // the share confirms the booking and stamps the real next-hearing id onto it.
        slot.setBookingId(bookingId);
        slot.setOuCode(session.getOuCode());
        slot.setSessionDate(session.getSessionDate().toString());
        slot.setDuration(perDayMinutes);
        if (session.getSessionStartTime() != null) {
            slot.setHearingStartTime(DateUtils.toIsoString(session.getSessionStartTime()));
        }
        slot.setSlotBased(session.getSlotBased());
        slot.setSource(SOURCE_RESERVE_UNCONFIRMED_SLOT);
        slot.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        return slot;
    }

    /**
     * CRA-468: takes the hold lock of every requested session until this transaction ends, so the
     * capacity check in {@link #toReservedSlot} and the write that follows cannot interleave with
     * another hold on the same session. {@link #reserveBulk} takes the same lock, so single and
     * bulk holds queue behind each other instead of overbooking a session that forbids it.
     *
     * <p>Taken in ascending key order, each key once, so two holds sharing sessions can never
     * deadlock; a bulk reservation takes one key and waits on no other. It is an advisory lock (see
     * {@link CourtScheduleRepository#acquireHoldLock}), so a share or a rota update never waits on
     * it. An unknown id is refused later by {@link #toReservedSlot}, as before. The days of a Crown
     * multi-day run are not locked: that path never refuses for capacity.
     */
    private void lockRequestedSessions(final List<ProvisionalSlot> requestedSlots) {
        requestedSlots.stream()
                .map(ProvisionalSlot::getCourtScheduleId)
                .filter(Objects::nonNull)
                .map(CourtScheduleRepository::holdLockKey)
                .distinct()
                .sorted()
                .forEach(courtScheduleRepository::acquireHoldLock);
    }

    /**
     * A bookingId that already carries a confirmed allocation ({@code expires_at IS NULL}) must
     * not be reserved over: the pipeline's hearing-wide release would silently drop the real
     * booking. Re-reserving over an existing UNCONFIRMED reservation is allowed — it refreshes or
     * moves the hold.
     *
     * <p>Returns the court schedule ids this bookingId already holds an (unconfirmed) reservation
     * against, reusing the same {@code findByBookingId} fetch the guard itself needed rather than
     * querying a second time — see {@link #toReservedSlot} for why that set matters for capacity.
     */
    private Set<String> guardAgainstConfirmedAllocation(final String bookingId) {
        final List<AllocatedListing> existingAllocations = allocatedListingRepository.findByBookingId(bookingId);
        final boolean hasConfirmedAllocation = existingAllocations.stream()
                .anyMatch(allocation -> allocation.getExpiresAt() == null);
        if (hasConfirmedAllocation) {
            throw new ConfirmedBookingExistsException(
                    "Booking " + bookingId + " already has a confirmed allocation — cannot reserve");
        }
        return existingAllocations.stream()
                .map(AllocatedListing::getCourtScheduleId)
                .collect(Collectors.toSet());
    }

    private AllocatedSlot toReservedSlot(final String bookingId, final ProvisionalSlot requested,
                                         final Set<String> ownHeldCourtScheduleIds) {
        final String sessionId = requested.getCourtScheduleId();

        // findCourtScheduleById projects via convertForOverbooking, which only populates
        // courtScheduleId/isOverbookingAllowed/active — not ouCode/sessionDate, which this method
        // needs. getCourtSchedulesByIdList uses the full-fields projection instead.
        final CourtSchedule session = courtScheduleRepository.getCourtSchedulesByIdList(List.of(sessionId)).stream()
                .filter(cs -> Boolean.TRUE.equals(cs.getActive()))
                .findFirst()
                .orElseThrow(() -> new NoSessionAvailableException("No session found for sessionId " + sessionId));

        final Integer duration = requested.getDuration();
        // A duration-based session counts this row's duration against its capacity. Coercing a
        // missing duration to 0 would write a row that holds no capacity at all, so the session
        // stays bookable by the next clerk while this booking believes it holds it. Reject instead
        // of guessing a default.
        if (!Boolean.TRUE.equals(session.getSlotBased()) && (duration == null || duration <= 0)) {
            throw new ValidationException(Json.createObjectBuilder()
                    .add(ERROR_MESSAGE, "duration is required and must be greater than zero for duration-based session "
                            + sessionId)
                    .build());
        }

        // Restores the capacity guarantee that used to live at share time in the UI's
        // validateSessionAvailability call, delegating to the same shared, already-tested rule
        // (SessionsService#validateSessionAvailabilityListMode) rather than a second copy of it —
        // a copy would drift, and isOverbookingAllowed is exactly the exemption a copy would lose.
        //
        // Skipped when this bookingId already holds a reservation on this exact session: a re-pick
        // under the same bookingId has saveBookedSlots release every one of its own rows,
        // hearing-wide, before taking the new ones — so this session's own hold is about to be
        // given back regardless of what the shared validator would say about it right now. Calling
        // the validator anyway would count that soon-to-be-released row against the clerk's own
        // re-pick and falsely reject a legal change of mind. A session the booking does NOT already
        // hold gets the ordinary check, in full, including against this booking's OTHER sessions.
        if (!ownHeldCourtScheduleIds.contains(sessionId)) {
            final Optional<String> capacityProblem =
                    sessionsService.validateSessionAvailabilityListMode(List.of(sessionId), duration);
            if (capacityProblem.isPresent()) {
                throw new NoCapacityException(capacityProblem.get());
            }
        }

        final AllocatedSlot slot = new AllocatedSlot();
        slot.setCourtScheduleId(sessionId);
        // booking_id, not hearing_id: this row holds no hearing yet. hearing_id stays null until
        // the share confirms the booking and stamps the real next-hearing id onto it.
        slot.setBookingId(bookingId);
        slot.setOuCode(session.getOuCode());
        slot.setSessionDate(session.getSessionDate().toString());
        slot.setDuration(duration == null ? 0 : duration);
        slot.setHearingStartTime(requested.getHearingStartTime());
        slot.setSlotBased(session.getSlotBased());
        slot.setSource(SOURCE_RESERVE_UNCONFIRMED_SLOT);
        // Expires at the end of the day the reservation is made, as a calendar date rather than an
        // instant — the purge job only cares whether "today" has moved past this date, not the
        // time of day. ZoneOffset.UTC keeps this deterministic regardless of the JVM's default zone.
        slot.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        return slot;
    }

    /**
     * CRA-468: holds up to {@code numberOfSlots} slots on one session for
     * POST /unconfirmedBookings/bulk, one fresh booking id per slot, and records the request so a
     * replay answers the same ids.
     *
     * <p>Joins the transaction opened by {@code ProvisionalBookingService} (class-level
     * {@code @Transactional}). Refusals are RETURNED, never thrown: an exception crossing a joined
     * {@code @Transactional} proxy marks the transaction rollback-only, and the commit would then
     * fail with a 500. Only an unexpected failure throws, and that rolls everything back.
     *
     * <p>Steps: claim the request id (a duplicate is a replay or a reuse); take the session's hold
     * lock and then read the session; refuse what cannot be booked; count what is free after the
     * lock; write every hold in one {@code saveBookedSlots} call, exactly as {@link #reserveAll}
     * does; log RESERVED per id; store the ids on the claim. Each hold is the same row a single reserve writes (see
     * {@link #bulkHold}), so status, re-hold, release and confirm work on it unchanged.
     */
    @Transactional
    public BulkReservationOutcome reserveBulk(final CourtschedulerCreateUnconfirmedBookingsBulk request) {
        final String requestId = request.getRequestId();
        final String fingerprint = fingerprintOf(request);

        if (bulkReservationRequestRepository.claim(requestId, request.getCourtScheduleId(), fingerprint) == 0) {
            final BulkReservationRequest stored = bulkReservationRequestRepository.findById(requestId)
                    .orElseThrow(() -> new IllegalStateException("No record for bulk request " + requestId));
            final boolean sameBody = fingerprint.equals(stored.getRequestFingerprint());
            if (sameBody && stored.bookingIdList().isEmpty()) {
                // A committed claim always carries its ids; an empty list here is a defect, not a 200 with no ids.
                throw new IllegalStateException(BULK_REQUEST + requestId + " is recorded without booking ids");
            }
            final BulkReservationOutcome outcome = sameBody
                    ? BulkReservationOutcome.replayed(stored.bookingIdList())
                    : BulkReservationOutcome.refused(BulkReservationOutcome.Status.REQUEST_ID_REUSED, null);
            logBulkOutcome(request, outcome);
            return outcome;
        }

        courtScheduleRepository.acquireHoldLock(CourtScheduleRepository.holdLockKey(request.getCourtScheduleId()));
        final Optional<uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule> found =
                courtScheduleRepository.findById(request.getCourtScheduleId());
        final Optional<BulkReservationOutcome> refusal = bulkRefusalFor(found, request);
        if (refusal.isPresent()) {
            releaseBulkClaim(requestId);
            logBulkOutcome(request, refusal.get());
            return refusal.get();
        }
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = found.get();

        final int wanted = request.getNumberOfSlots();
        final int granted = Boolean.TRUE.equals(session.isOverbookingAllowed())
                ? wanted
                : Math.min(wanted, sessionsService.bookableCount(session, request.getDuration()));
        if (granted <= 0) {
            releaseBulkClaim(requestId);
            final BulkReservationOutcome full = BulkReservationOutcome.refused(BulkReservationOutcome.Status.SESSION_FULL, null);
            logBulkOutcome(request, full);
            return full;
        }

        final List<AllocatedSlot> holds = new ArrayList<>(granted);
        for (int i = 0; i < granted; i++) {
            holds.add(bulkHold(session, request));
        }
        final List<String> bookingIds = holds.stream().map(AllocatedSlot::getBookingId).toList();
        final Result result = courtScheduleRepository.saveBookedSlots(holds, false, false, false);
        final List<AllocatedListing> rows = allocatedListingRepository.findUnconfirmedByBookingIds(bookingIds);
        if (!Boolean.TRUE.equals(result.getSuccess()) || rows.size() != granted) {
            throw new IllegalStateException(BULK_REQUEST + requestId + " wrote " + rows.size() + " of " + granted
                    + " holds: " + result.getMsg());
        }
        bookingLogRepository.record(BookingState.RESERVED, rows);
        final int grantRows = bulkReservationRequestRepository.recordGrant(requestId, String.join(",", bookingIds));
        if (grantRows != ONE_ROW) {
            throw new IllegalStateException(BULK_REQUEST + requestId + ": grant updated " + grantRows + " rows, expected 1");
        }
        final BulkReservationOutcome outcome = BulkReservationOutcome.granted(bookingIds);
        logBulkOutcome(request, outcome);
        return outcome;
    }

    /**
     * CRA-468: why this session cannot take the bulk request, checked after the hold lock and
     * before anything is counted or written. Missing or inactive: SESSION_NOT_AVAILABLE.
     * Duration-based with the AM/PM split: SESSION_NOT_SUPPORTED (its per-bucket charge is not
     * modelled). Then the session-dependent 400s: duration on a duration-based session, a CROWN
     * multi-day duration, and a start time whose UTC date is not the session's date.
     */
    private static Optional<BulkReservationOutcome> bulkRefusalFor(
            final Optional<uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule> found,
            final CourtschedulerCreateUnconfirmedBookingsBulk request) {
        if (found.isEmpty() || !Boolean.TRUE.equals(found.get().isActive())) {
            return Optional.of(BulkReservationOutcome.refused(BulkReservationOutcome.Status.SESSION_NOT_AVAILABLE, null));
        }
        final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session = found.get();
        final String sessionId = session.getCourtScheduleId();
        if (!session.isSlotBased()) {
            if (Boolean.TRUE.equals(session.isSupportAdSplit())) {
                return Optional.of(BulkReservationOutcome.refused(BulkReservationOutcome.Status.SESSION_NOT_SUPPORTED, null));
            }
            final Integer duration = request.getDuration();
            if (duration == null || duration <= 0) {
                return Optional.of(invalidBulk(
                        "duration is required and must be greater than zero for duration-based session " + sessionId));
            }
            if (JURISDICTION_CROWN.equalsIgnoreCase(session.getJurisdiction()) && duration > MINUTES_IN_DAY) {
                return Optional.of(invalidBulk("duration over " + MINUTES_IN_DAY
                        + " minutes (a multi-day booking) is not supported for bulk reservation on session " + sessionId));
            }
        }
        final LocalDate startDate = DateUtils.toOffsetDateTime(request.getHearingStartTime())
                .withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        if (!Objects.equals(startDate, session.getSessionDate())) {
            return Optional.of(invalidBulk("hearingStartTime " + request.getHearingStartTime()
                    + " is not on the date of session " + sessionId + " (" + session.getSessionDate() + ")"));
        }
        return Optional.empty();
    }

    private static BulkReservationOutcome invalidBulk(final String detail) {
        return BulkReservationOutcome.refused(BulkReservationOutcome.Status.INVALID, detail);
    }

    /** CRA-468: exactly one row, or the whole transaction fails; a refusal never leaves a claim behind. */
    private void releaseBulkClaim(final String requestId) {
        final int deleted = bulkReservationRequestRepository.releaseClaim(requestId);
        if (deleted != ONE_ROW) {
            throw new IllegalStateException(BULK_REQUEST + requestId + ": claim release deleted " + deleted + " rows, expected 1");
        }
    }

    /**
     * CRA-468: one hold, built with exactly the fields {@link #toReservedSlot} sets (a
     * copy, so the single path stays untouched), from the session read under the hold lock and a
     * fresh booking id.
     */
    private static AllocatedSlot bulkHold(final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule session,
                                          final CourtschedulerCreateUnconfirmedBookingsBulk request) {
        final Integer duration = request.getDuration();
        final AllocatedSlot slot = new AllocatedSlot();
        slot.setCourtScheduleId(session.getCourtScheduleId());
        slot.setBookingId(UUID.randomUUID().toString());
        slot.setOuCode(session.getOuCode());
        slot.setSessionDate(session.getSessionDate().toString());
        slot.setDuration(duration == null ? 0 : duration);
        slot.setHearingStartTime(request.getHearingStartTime());
        slot.setSlotBased(session.isSlotBased());
        slot.setSource(SOURCE_RESERVE_UNCONFIRMED_SLOT);
        slot.setExpiresAt(LocalDate.now(ZoneOffset.UTC));
        return slot;
    }

    /**
     * CRA-468: what "the same body" means for a replay. The start time is compared as an
     * instant, so {@code ...T10:00:00.000Z} and {@code ...T10:00Z} match; an absent duration is
     * "null", so it never equals 0.
     */
    /* default */ static String fingerprintOf(final CourtschedulerCreateUnconfirmedBookingsBulk request) {
        return String.join("|",
                request.getCourtScheduleId(),
                DateUtils.toOffsetDateTime(request.getHearingStartTime()).toInstant().toString(),
                String.valueOf(request.getDuration()),
                String.valueOf(request.getNumberOfSlots()));
    }

    private static void logBulkOutcome(final CourtschedulerCreateUnconfirmedBookingsBulk request,
                                       final BulkReservationOutcome outcome) {
        LOGGER.info("bulk reservation requestId={} courtScheduleId={} requested={} granted={} outcome={}",
                Encode.forJava(request.getRequestId()), Encode.forJava(request.getCourtScheduleId()),
                request.getNumberOfSlots(), outcome.bookingIds().size(), outcome.status());
    }
}
