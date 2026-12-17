package uk.gov.moj.cpp.courtscheduler.repository;

import uk.gov.moj.cpp.courtscheduler.persist.entity.BulkReservationRequest;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * LPT-2770 Part A: the idempotency record of POST /unconfirmedBookings/bulk. Every write is a
 * native statement joined to the caller's transaction, so the record commits or rolls back with
 * the holds it describes.
 *
 * <p>The claim is an {@code INSERT ... ON CONFLICT DO NOTHING}, never {@code save()}: with an
 * assigned id {@code save()} merges, and a concurrent duplicate then fails at flush with a unique
 * violation that poisons the transaction. A concurrent claim of the same id instead waits on the
 * primary key until the first transaction ends, then sees 0 (committed) or 1 (rolled back or
 * released).
 */
@Repository
public interface BulkReservationRequestRepository extends JpaRepository<BulkReservationRequest, String> {

    /** 1 when this transaction now owns the request id; 0 when it was already recorded. Never throws on a duplicate. */
    @Modifying
    @Query(value = """
            INSERT INTO bulk_reservation_request (request_id, court_schedule_id, request_fingerprint)
            VALUES (:requestId, :courtScheduleId, :fingerprint)
            ON CONFLICT (request_id) DO NOTHING
            """, nativeQuery = true)
    int claim(@Param("requestId") String requestId,
              @Param("courtScheduleId") String courtScheduleId,
              @Param("fingerprint") String fingerprint);

    /** Stores the granted booking ids, comma-joined in grant order. Returns the rows updated. */
    @Modifying
    @Query(value = "UPDATE bulk_reservation_request SET booking_ids = :bookingIds WHERE request_id = :requestId",
            nativeQuery = true)
    int recordGrant(@Param("requestId") String requestId, @Param("bookingIds") String bookingIds);

    /** Forgets a claim whose request was refused, so a replay is evaluated afresh. Returns the rows deleted. */
    @Modifying
    @Query(value = "DELETE FROM bulk_reservation_request WHERE request_id = :requestId", nativeQuery = true)
    int releaseClaim(@Param("requestId") String requestId);
}
