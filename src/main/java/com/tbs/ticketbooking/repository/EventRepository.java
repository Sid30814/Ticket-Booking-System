package com.tbs.ticketbooking.repository;

import com.tbs.ticketbooking.entity.Event;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface EventRepository extends JpaRepository<Event, UUID> {

    Page<Event> findByStatus(Event.EventStatus status, Pageable pageable);

    @Query("SELECT e FROM Event e WHERE e.status = 'ACTIVE' AND e.availableSeats > 0")
    Page<Event> findAvailableEvents(Pageable pageable);

    /**
     * Row lock on the event. Taken by every path that changes available_seats
     * (reserve, cancel, expire, failed payment) so the counter never loses an update.
     * Lock order everywhere is: booking → event → seats (prevents deadlocks).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM Event e WHERE e.id = :id")
    Optional<Event> findByIdForUpdate(@Param("id") UUID id);

    List<Event> findByTmdbIdAndStatusOrderByEventDateAsc(Long tmdbId, Event.EventStatus status);
}
