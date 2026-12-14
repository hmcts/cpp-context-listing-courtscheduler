package uk.gov.moj.cpp.courtscheduler.repository;

import static java.util.UUID.randomUUID;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.hamcrest.MatcherAssert.assertThat;

import uk.gov.moj.cpp.courtscheduler.openapi.model.ProvisionalSlot;
import uk.gov.moj.cpp.courtscheduler.persist.entity.CourtSchedule;
import uk.gov.moj.cpp.courtscheduler.persist.entity.ProvisionalBooking;
import uk.gov.moj.cpp.courtscheduler.persist.entity.ProvisionalBookingKey;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.persistence.EntityManager;

import org.springframework.beans.factory.annotation.Autowired;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;


class ProvisionalBookingRepositoryTest extends uk.gov.moj.cpp.courtscheduler.repository.AbstractRepositoryTest {

    @Autowired
    private CourtScheduleRepository courtScheduleRepository;
    @Autowired
    private ProvisionalBookingRepository provisionalBookingRepository;
    @Autowired
    private EntityManager entityManager;
    // Native: loading a row whose session a test deleted would fail on its eager session.
    @AfterEach
    public void tearDown() {
        entityManager.createNativeQuery("DELETE FROM provisional_booking").executeUpdate();
    }

    @Test
    void shouldSave() {
        final ProvisionalBooking provisionalBooking = random(ProvisionalBooking.class);
        courtScheduleRepository.save(provisionalBooking.getProvisionalBookingKey().getCourtSchedule());

        provisionalBookingRepository.save(provisionalBooking);
        final ProvisionalBooking by = provisionalBookingRepository.findBy(provisionalBooking.getProvisionalBookingKey());

        assertThat(by, notNullValue());

    }

    @Test
    void shouldGetCourtScheduleInfo() {
        // given
        final CourtSchedule courtSchedule = random(CourtSchedule.class);
        courtScheduleRepository.save(courtSchedule);
        final String bookingId1 = random(String.class);
        final String bookingId2 = random(String.class);
        final String otherBookingId = random(String.class);

        // provisional booking 1
        final ProvisionalBookingKey provisionalBookingKey1 = new ProvisionalBookingKey(courtSchedule, bookingId1);
        final ProvisionalBooking provisionalBooking1 = random(ProvisionalBooking.class);
        provisionalBooking1.setProvisionalBookingKey(provisionalBookingKey1);

        // provisional booking 2
        final ProvisionalBookingKey provisionalBookingKey2 = new ProvisionalBookingKey(courtSchedule, bookingId2);
        final ProvisionalBooking provisionalBooking2 = random(ProvisionalBooking.class);
        provisionalBooking2.setProvisionalBookingKey(provisionalBookingKey2);

        // provisional booking 3
        final ProvisionalBookingKey provisionalBookingKeyOther = new ProvisionalBookingKey(courtSchedule, otherBookingId);
        final ProvisionalBooking provisionalBooking3 = random(ProvisionalBooking.class);
        provisionalBooking3.setProvisionalBookingKey(provisionalBookingKeyOther);


        provisionalBookingRepository.save(provisionalBooking1);
        provisionalBookingRepository.save(provisionalBooking2);
        provisionalBookingRepository.save(provisionalBooking3);

        final Map<String, Instant> courtScheduleInfo = provisionalBookingRepository.getCourtScheduleInfo(List.of(bookingId1));
        assertThat(courtScheduleInfo, notNullValue());
        assertThat(courtScheduleInfo.get(courtSchedule.getCourtScheduleId()), is(provisionalBooking1.getHearingStartTime()));

    }

    @Test
    void shouldFindByBookingId() {
        final ProvisionalBooking provisionalBooking = random(ProvisionalBooking.class);
        courtScheduleRepository.save(provisionalBooking.getProvisionalBookingKey().getCourtSchedule());

        provisionalBookingRepository.save(provisionalBooking);
        final Optional<ProvisionalBooking> byBookingId = provisionalBookingRepository.findByBookingId(provisionalBooking.getProvisionalBookingKey().getBookingId());

        assertThat(byBookingId.isPresent(), is(true));
    }

    @Test
    void shouldFindByProvisionalBookingList_providedBookingIds() {
        final List<String> bookingIds = new ArrayList<>();
        final String bookingId = random(String.class);
        bookingIds.add(bookingId);
        final ProvisionalBooking provisionalBooking1 = random(ProvisionalBooking.class);
        final ProvisionalBooking provisionalBooking2 = random(ProvisionalBooking.class);
        provisionalBooking1.getProvisionalBookingKey().setBookingId(bookingId);
        provisionalBooking2.getProvisionalBookingKey().setBookingId(bookingId);
        courtScheduleRepository.save(provisionalBooking1.getProvisionalBookingKey().getCourtSchedule());
        courtScheduleRepository.save(provisionalBooking2.getProvisionalBookingKey().getCourtSchedule());
        provisionalBookingRepository.save(provisionalBooking1);
        provisionalBookingRepository.save(provisionalBooking2);

        final List<ProvisionalBooking> provisionalBookingList = provisionalBookingRepository.findByBookingIdIn(bookingIds);

        assertThat(provisionalBookingList.isEmpty(), is(false));
        assertThat(provisionalBookingList.size(), is(2));
    }

    /**
     * LPT-2765: the rota clean-up deletes sessions older than six months and leaves their
     * provisional_booking rows behind (there is no foreign key). Loading such a row fails on its
     * eager session, which turned GET /unconfirmedBooking into a 500 and sent progression's
     * next-hearings request to the DLQ. A row whose session is gone is left out instead.
     */
    @Test
    void shouldLeaveOutRowsWhoseSessionHasBeenDeleted() {
        final String bookingId = random(String.class);
        final ProvisionalBooking onKeptSession = random(ProvisionalBooking.class);
        final ProvisionalBooking onDeletedSession = random(ProvisionalBooking.class);
        onKeptSession.getProvisionalBookingKey().setBookingId(bookingId);
        onDeletedSession.getProvisionalBookingKey().setBookingId(bookingId);
        courtScheduleRepository.save(onKeptSession.getProvisionalBookingKey().getCourtSchedule());
        courtScheduleRepository.save(onDeletedSession.getProvisionalBookingKey().getCourtSchedule());
        provisionalBookingRepository.save(onKeptSession);
        provisionalBookingRepository.save(onDeletedSession);
        entityManager.flush();
        entityManager.createNativeQuery("DELETE FROM court_schedule WHERE id = :id")
                .setParameter("id", onDeletedSession.getProvisionalBookingKey().getCourtSchedule().getCourtScheduleId())
                .executeUpdate();
        entityManager.clear();

        final List<ProvisionalBooking> found = provisionalBookingRepository.findByBookingIdIn(List.of(bookingId));

        assertThat(found.size(), is(1));
        assertThat(found.get(0).getProvisionalBookingKey().getCourtSchedule().getCourtScheduleId(),
                is(onKeptSession.getProvisionalBookingKey().getCourtSchedule().getCourtScheduleId()));
    }

    @Test
    void shouldSaveProvisionalBooking() {
        final CourtSchedule courtSchedule = random(CourtSchedule.class);
        final ProvisionalSlot provisionalSlot = new ProvisionalSlot()
                .courtScheduleId(courtSchedule.getCourtScheduleId())
                .hearingStartTime("2020-01-01T11:00:00.000Z");
        final String bookingId = randomUUID().toString();

        courtScheduleRepository.save(courtSchedule);
        provisionalBookingRepository.saveProvisionalBooking(provisionalSlot, bookingId, courtSchedule);

        assertNotNull(provisionalBookingRepository.findByBookingId(bookingId).get());
    }
}
