package com.tbs.ticketbooking.repository;

import com.tbs.ticketbooking.entity.Event;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface EventRepository extends JpaRepository<Event, UUID> {

    Page<Event> findByStatus(Event.EventStatus status, Pageable pageable);

    @Query("SELECT e FROM Event e WHERE e.status = 'ACTIVE' AND e.availableSeats > 0")
    Page<Event> findAvailableEvents(Pageable pageable);

    List<Event> findByTmdbIdAndStatusOrderByEventDateAsc(Long tmdbId, Event.EventStatus status);
}
