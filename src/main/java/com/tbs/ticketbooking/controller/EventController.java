package com.tbs.ticketbooking.controller;

import com.tbs.ticketbooking.entity.Event;
import com.tbs.ticketbooking.entity.Seat;
import com.tbs.ticketbooking.service.impl.EventServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/events")
@RequiredArgsConstructor
public class EventController {

    private final EventServiceImpl eventService;

    /** GET /api/events?page=0&size=20&sort=eventDate,asc */
    @GetMapping
    public ResponseEntity<Page<Event>> listEvents(
            @RequestParam(defaultValue = "0")  int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "eventDate") String sortBy) {
        Pageable pageable = PageRequest.of(page, size, Sort.by(sortBy).ascending());
        return ResponseEntity.ok(eventService.getAvailableEvents(pageable));
    }

    /** GET /api/events/{id} */
    @GetMapping("/{id}")
    public ResponseEntity<Event> getEvent(@PathVariable UUID id) {
        return ResponseEntity.ok(eventService.getEventById(id));
    }

    /** GET /api/events/{id}/seats — available seats only */
    @GetMapping("/{id}/seats")
    public ResponseEntity<List<Seat>> getAvailableSeats(@PathVariable UUID id) {
        return ResponseEntity.ok(eventService.getAvailableSeats(id));
    }

    /** GET /api/events/movie/{tmdbId}/showtimes — all showtimes for a movie */
    @GetMapping("/movie/{tmdbId}/showtimes")
    public ResponseEntity<List<Event>> getShowtimes(@PathVariable Long tmdbId) {
        return ResponseEntity.ok(eventService.getShowtimesByTmdbId(tmdbId));
    }

    /** POST /api/events — Admin only */
    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Event> createEvent(@RequestBody Event event) {
        return ResponseEntity.status(201).body(eventService.createEvent(event));
    }
}
