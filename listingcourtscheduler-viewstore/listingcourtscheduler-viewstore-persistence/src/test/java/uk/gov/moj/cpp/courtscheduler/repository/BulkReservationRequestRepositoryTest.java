package uk.gov.moj.cpp.courtscheduler.repository;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import uk.gov.moj.cpp.courtscheduler.persist.entity.BulkReservationRequest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * CRA-468: the idempotency record of POST /unconfirmedBookings/bulk, and the session hold lock,
 * against a real Postgres running the production changelog (so changeset 058 must parse).
 *
 * <p>The top-level tests run in the test-managed transaction. The nested class runs without one,
 * so each side of a race commits for real in its own {@link TransactionTemplate} on its own
 * thread. Every wait is bounded.
 */
class BulkReservationRequestRepositoryTest extends AbstractRepositoryTest {

    private static final String SESSION = "bulk-session";
    private static final String FINGERPRINT = "bulk-session|2026-12-22T10:00:00Z|null|3";
    private static final String OTHER_FINGERPRINT = "bulk-session|2026-12-22T10:00:00Z|null|4";
    // CRA-468: shared booking id (PMD AvoidDuplicateLiterals)
    private static final String BOOKING_B1 = "b-1";
    // CRA-468: long before any record another test commits
    private static final Instant RECORDED_IN_2000 = Instant.parse("2000-01-01T00:00:00Z");

    @Autowired
    private BulkReservationRequestRepository repository;

    @Autowired
    private CourtScheduleRepository courtScheduleRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManager entityManager;

    // R1
    @Test
    void claimOwnsANewRequestIdOnceAndLeavesTheIdsEmpty() {
        final String requestId = newRequestId();

        assertEquals(1, repository.claim(requestId, SESSION, FINGERPRINT));
        assertEquals(0, repository.claim(requestId, SESSION, OTHER_FINGERPRINT));

        final BulkReservationRequest stored = repository.findById(requestId).orElseThrow();
        assertEquals(FINGERPRINT, stored.getRequestFingerprint());
        assertEquals(SESSION, stored.getCourtScheduleId());
        assertNull(stored.getBookingIds());
        assertEquals(List.of(), stored.bookingIdList());
    }

    // R2
    @Test
    void recordGrantStoresTheIdsInGrantOrder() {
        final String requestId = newRequestId();
        repository.claim(requestId, SESSION, FINGERPRINT);

        assertEquals(1, repository.recordGrant(requestId, "id-c,id-a,id-b"));

        assertEquals(List.of("id-c", "id-a", "id-b"), repository.findById(requestId).orElseThrow().bookingIdList());
    }

    // R3
    @Test
    void aReleasedClaimCanBeClaimedAgain() {
        final String requestId = newRequestId();
        repository.claim(requestId, SESSION, FINGERPRINT);

        assertEquals(1, repository.releaseClaim(requestId));
        assertEquals(0, repository.releaseClaim(requestId));
        assertEquals(1, repository.claim(requestId, SESSION, FINGERPRINT));
    }

    // R3b: the purge forgets only requests recorded before the cutoff. The record is back-dated
    // to 2000 and the cutoffs sit around then, so no other test's record is ever touched and the
    // counts can be asserted exactly.
    @Test
    void deleteRecordedBeforeForgetsOnlyRequestsOlderThanTheCutoff() {
        final String requestId = newRequestId();
        repository.claim(requestId, SESSION, FINGERPRINT);
        repository.recordGrant(requestId, BOOKING_B1);
        entityManager.createNativeQuery("UPDATE bulk_reservation_request SET created_at = :at WHERE request_id = :id")
                .setParameter("at", RECORDED_IN_2000)
                .setParameter("id", requestId)
                .executeUpdate();

        // existsById queries the table: a native DELETE does not evict a loaded entity.
        assertEquals(0, repository.deleteRecordedBefore(RECORDED_IN_2000));
        assertTrue(repository.existsById(requestId));

        assertEquals(1, repository.deleteRecordedBefore(RECORDED_IN_2000.plusSeconds(1)));
        assertFalse(repository.existsById(requestId));
    }

    // R4: the hold lock runs on Postgres (the native query maps) and is re-entrant in one transaction
    @Test
    void acquireHoldLockTakesTheLockInsideATransactionAndCanBeTakenAgain() {
        final int key = CourtScheduleRepository.holdLockKey(UUID.randomUUID().toString());

        assertEquals(1, courtScheduleRepository.acquireHoldLock(key));
        assertEquals(1, courtScheduleRepository.acquireHoldLock(key));
    }

    // R4: MANDATORY - without a transaction the lock would be released at once
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void acquireHoldLockRefusesToRunOutsideATransaction() {
        final int key = CourtScheduleRepository.holdLockKey(UUID.randomUUID().toString());

        assertThrows(IllegalTransactionStateException.class, () -> courtScheduleRepository.acquireHoldLock(key));
    }

    private static String newRequestId() {
        return "bulk-" + UUID.randomUUID();
    }

    /** R5-R7: two transactions racing on one request id, each committing for real. */
    /* package */ @Nested
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    class TwoTransactions {

        private ExecutorService threads;
        private TransactionTemplate template;

        @BeforeEach
        void setUp() {
            threads = Executors.newFixedThreadPool(2);
            template = new TransactionTemplate(transactionManager);
        }

        @AfterEach
        void tearDown() {
            threads.shutdownNow();
        }

        // R5
        @Test
        @Transactional(propagation = Propagation.NOT_SUPPORTED)
        void aConcurrentReplayWaitsForTheFirstCallAndThenSeesItsIds() throws Exception {
            final String requestId = newRequestId();
            final Race race = startRaceAgainstAClaimOf(requestId);

            final Future<Seen> replay = threads.submit(() -> claimAndRead(requestId, FINGERPRINT));
            assertThrows(TimeoutException.class, () -> replay.get(500, MILLISECONDS));

            race.finish(() -> repository.recordGrant(requestId, "a-1,a-2"));

            final Seen seen = replay.get(10, SECONDS);
            assertEquals(0, seen.claimed());
            assertEquals(FINGERPRINT, seen.fingerprint());
            assertEquals(List.of("a-1", "a-2"), seen.bookingIds());
        }

        // R6
        @Test
        @Transactional(propagation = Propagation.NOT_SUPPORTED)
        void aConcurrentReuseWithAnotherBodySeesTheFirstCallsFingerprint() throws Exception {
            final String requestId = newRequestId();
            final Race race = startRaceAgainstAClaimOf(requestId);

            final Future<Seen> reuse = threads.submit(() -> claimAndRead(requestId, OTHER_FINGERPRINT));
            assertThrows(TimeoutException.class, () -> reuse.get(500, MILLISECONDS));

            race.finish(() -> repository.recordGrant(requestId, "a-1"));

            final Seen seen = reuse.get(10, SECONDS);
            assertEquals(0, seen.claimed());
            assertEquals(FINGERPRINT, seen.fingerprint());
        }

        // R7, variant 1
        @Test
        @Transactional(propagation = Propagation.NOT_SUPPORTED)
        void whenTheFirstCallRollsBackTheWaitingCallOwnsTheRequestId() throws Exception {
            final String requestId = newRequestId();
            final CountDownLatch claimed = new CountDownLatch(1);
            final CountDownLatch rollBack = new CountDownLatch(1);
            final Future<?> first = threads.submit(() -> template.executeWithoutResult(status -> {
                assertEquals(1, repository.claim(requestId, SESSION, FINGERPRINT));
                claimed.countDown();
                awaitOrFail(rollBack);
                status.setRollbackOnly();
            }));
            assertTrue(claimed.await(10, SECONDS));

            final Future<Integer> second = threads.submit(() -> claimAndGrant(requestId, BOOKING_B1));
            assertThrows(TimeoutException.class, () -> second.get(500, MILLISECONDS));

            rollBack.countDown();
            first.get(10, SECONDS);

            assertEquals(1, second.get(10, SECONDS));
            assertEquals(List.of(BOOKING_B1), repository.findById(requestId).orElseThrow().bookingIdList());
        }

        // R7, variant 2: the first call is refused and forgets its claim, as a refusal does
        @Test
        @Transactional(propagation = Propagation.NOT_SUPPORTED)
        void whenTheFirstCallReleasesItsClaimTheWaitingCallOwnsTheRequestId() throws Exception {
            final String requestId = newRequestId();
            final Race race = startRaceAgainstAClaimOf(requestId);

            final Future<Integer> second = threads.submit(() -> claimAndGrant(requestId, BOOKING_B1));
            assertThrows(TimeoutException.class, () -> second.get(500, MILLISECONDS));

            race.finish(() -> assertEquals(1, repository.releaseClaim(requestId)));

            assertEquals(1, second.get(10, SECONDS));
            assertEquals(List.of(BOOKING_B1), repository.findById(requestId).orElseThrow().bookingIdList());
        }

        // CRA-468: the hold lock really blocks a second hold on the session until the first commits
        @Test
        @Transactional(propagation = Propagation.NOT_SUPPORTED)
        void aSecondHoldLockOnTheSameSessionWaitsUntilTheFirstTransactionEnds() throws Exception {
            final int key = CourtScheduleRepository.holdLockKey(UUID.randomUUID().toString());
            final CountDownLatch commit = new CountDownLatch(1);
            final Future<?> first = holdTheLockUntil(key, commit);

            final Future<Integer> second = threads.submit(() -> template.execute(
                    status -> courtScheduleRepository.acquireHoldLock(key)));
            assertThrows(TimeoutException.class, () -> second.get(500, MILLISECONDS));

            commit.countDown();
            first.get(10, SECONDS);
            assertEquals(1, second.get(10, SECONDS));
        }

        // CRA-468: a share or a rota update writes court_schedule rows and must never wait on a
        // hold lock, or a multi-session hold could deadlock with it
        @Test
        @Transactional(propagation = Propagation.NOT_SUPPORTED)
        void anUpdateOfTheSessionRowDoesNotWaitOnItsHoldLock() throws Exception {
            final String sessionId = persistRandomCourtSchedule();
            final CountDownLatch commit = new CountDownLatch(1);
            final Future<?> first = holdTheLockUntil(CourtScheduleRepository.holdLockKey(sessionId), commit);

            final Future<?> update = threads.submit(() -> template.executeWithoutResult(status -> {
                final uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule row =
                        courtScheduleRepository.findById(sessionId).orElseThrow();
                row.setMaxSlots(7);
                courtScheduleRepository.saveAndFlush(row);
            }));
            try {
                update.get(10, SECONDS);
            } finally {
                commit.countDown();
                first.get(10, SECONDS);
            }
            assertEquals(7, courtScheduleRepository.findById(sessionId).orElseThrow().getMaxSlots());
        }

        /** Starts a transaction that takes the hold lock on {@code key} and stays open until {@code commit}. */
        private Future<?> holdTheLockUntil(final int key, final CountDownLatch commit) throws InterruptedException {
            final CountDownLatch locked = new CountDownLatch(1);
            final Future<?> first = threads.submit(() -> template.executeWithoutResult(status -> {
                assertEquals(1, courtScheduleRepository.acquireHoldLock(key));
                locked.countDown();
                awaitOrFail(commit);
            }));
            assertTrue(locked.await(10, SECONDS));
            return first;
        }

        /** Starts transaction A, which claims the id and then holds its transaction open until finished. */
        private Race startRaceAgainstAClaimOf(final String requestId) throws InterruptedException {
            final CountDownLatch claimed = new CountDownLatch(1);
            final CountDownLatch proceed = new CountDownLatch(1);
            final Runnable[] lastStep = new Runnable[1];
            final Future<?> first = threads.submit(() -> template.executeWithoutResult(status -> {
                assertEquals(1, repository.claim(requestId, SESSION, FINGERPRINT));
                claimed.countDown();
                awaitOrFail(proceed);
                lastStep[0].run();
            }));
            assertTrue(claimed.await(10, SECONDS));
            return new Race(first, proceed, lastStep);
        }

        private Seen claimAndRead(final String requestId, final String fingerprint) {
            return template.execute(status -> {
                final int claimed = repository.claim(requestId, SESSION, fingerprint);
                final BulkReservationRequest stored = repository.findById(requestId).orElseThrow();
                return new Seen(claimed, stored.getRequestFingerprint(), stored.bookingIdList());
            });
        }

        private Integer claimAndGrant(final String requestId, final String bookingIds) {
            return template.execute(status -> {
                final int claimed = repository.claim(requestId, SESSION, FINGERPRINT);
                if (claimed > 0) {
                    repository.recordGrant(requestId, bookingIds);
                }
                return claimed;
            });
        }
    }

    private static void awaitOrFail(final CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, SECONDS));
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    /** What transaction B saw: its claim's row count, then the stored record. */
    private record Seen(int claimed, String fingerprint, List<String> bookingIds) {
    }

    /** Transaction A, blocked after its claim until {@link #finish} runs its last step and commits. */
    private record Race(Future<?> first, CountDownLatch proceed, Runnable[] lastStep) {

        /* default */ void finish(final Runnable step) throws Exception {
            lastStep[0] = step;
            proceed.countDown();
            first.get(10, SECONDS);
        }
    }
}
