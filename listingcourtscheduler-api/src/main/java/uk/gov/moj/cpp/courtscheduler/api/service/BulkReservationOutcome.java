package uk.gov.moj.cpp.courtscheduler.api.service;

import java.util.List;

/**
 * LPT-2770 Part A: what {@link ReservationService#reserveBulk} decided. Refusals are values, so
 * that nothing is thrown inside the transaction: an exception crossing a joined
 * {@code @Transactional} proxy marks the transaction rollback-only and the commit then fails.
 *
 * @param status     the decision
 * @param bookingIds the granted (or replayed) ids in grant order; empty for a refusal
 * @param detail     the 400 message for {@link Status#INVALID}; null otherwise
 */
public record BulkReservationOutcome(Status status, List<String> bookingIds, String detail) {

    /** LPT-2770 Part A: the possible decisions. */
    public enum Status {
        GRANTED, REPLAYED, SESSION_FULL, SESSION_NOT_AVAILABLE, SESSION_NOT_SUPPORTED, REQUEST_ID_REUSED, INVALID
    }

    public BulkReservationOutcome {
        bookingIds = bookingIds == null ? List.of() : List.copyOf(bookingIds);
    }

    public static BulkReservationOutcome granted(final List<String> bookingIds) {
        return new BulkReservationOutcome(Status.GRANTED, bookingIds, null);
    }

    public static BulkReservationOutcome replayed(final List<String> bookingIds) {
        return new BulkReservationOutcome(Status.REPLAYED, bookingIds, null);
    }

    public static BulkReservationOutcome refused(final Status status, final String detail) {
        return new BulkReservationOutcome(status, List.of(), detail);
    }
}
