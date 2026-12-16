package uk.gov.moj.cpp.courtscheduler.persist.entity;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * LPT-2770 Part A: one row of {@code bulk_reservation_request}, the idempotency record of a
 * POST /unconfirmedBookings/bulk call that held slots. Written only through the native queries of
 * {@code BulkReservationRequestRepository} (claim, record the grant, release the claim); read with
 * {@code findById}.
 */
@Entity
@Table(name = "bulk_reservation_request")
public class BulkReservationRequest {

    private static final String SEPARATOR = ",";

    @Id
    @Column(name = "request_id", nullable = false)
    private String requestId;

    @Column(name = "court_schedule_id", nullable = false)
    private String courtScheduleId;

    @Column(name = "request_fingerprint", nullable = false)
    private String requestFingerprint;

    @Column(name = "booking_ids")
    private String bookingIds;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(final String requestId) {
        this.requestId = requestId;
    }

    public String getCourtScheduleId() {
        return courtScheduleId;
    }

    public void setCourtScheduleId(final String courtScheduleId) {
        this.courtScheduleId = courtScheduleId;
    }

    public String getRequestFingerprint() {
        return requestFingerprint;
    }

    public void setRequestFingerprint(final String requestFingerprint) {
        this.requestFingerprint = requestFingerprint;
    }

    public String getBookingIds() {
        return bookingIds;
    }

    public void setBookingIds(final String bookingIds) {
        this.bookingIds = bookingIds;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** LPT-2770 Part A: the granted booking ids in grant order; empty while the grant is not recorded. */
    public List<String> bookingIdList() {
        if (bookingIds == null || bookingIds.isEmpty()) {
            return List.of();
        }
        return Arrays.asList(bookingIds.split(SEPARATOR));
    }
}
