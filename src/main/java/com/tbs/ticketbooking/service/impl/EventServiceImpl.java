package com.tbs.ticketbooking.service.impl;

import com.tbs.ticketbooking.entity.Event;
import com.tbs.ticketbooking.entity.Seat;
import com.tbs.ticketbooking.exception.BookingException;
import com.tbs.ticketbooking.repository.EventRepository;
import com.tbs.ticketbooking.repository.SeatRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class EventServiceImpl {

    private final EventRepository eventRepository;
    private final SeatRepository  seatRepository;

    @Transactional(readOnly = true)
    public Page<Event> getAvailableEvents(Pageable pageable) {
        return eventRepository.findByStatus(Event.EventStatus.ACTIVE, pageable);
    }

    @Cacheable(value = "event", key = "#id")
    @Transactional(readOnly = true)
    public Event getEventById(UUID id) {
        return eventRepository.findById(id)
            .orElseThrow(() -> BookingException.notFound("Event", id));
    }

    @Transactional(readOnly = true)
    public List<Event> getAvailableSeats(UUID eventId) {
        getEventById(eventId); // validates event exists
        return seatRepository.findByEventIdAndStatus(eventId, Seat.SeatStatus.AVAILABLE);
    }

    @Transactional(readOnly = true)
    public List<Event> getShowtimesByTmdbId(Long tmdbId) {
        return eventRepository.findByTmdbIdAndStatusOrderByEventDateAsc(tmdbId, Event.EventStatus.ACTIVE);
    }

    @CacheEvict(value = {"events", "event"}, allEntries = true)
    @Transactional
    public Event createEvent(Event event) {
        return eventRepository.save(event);
    }
}
