package com.tbs.ticketbooking.config;

import com.tbs.ticketbooking.entity.Event;
import com.tbs.ticketbooking.entity.Seat;
import com.tbs.ticketbooking.repository.EventRepository;
import com.tbs.ticketbooking.repository.SeatRepository;
import com.tbs.ticketbooking.service.TmdbSyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Seeds a handful of demo events (with seats) into the database on startup
 * when the database is empty.
 *
 * Active on the default profile only (i.e. NOT when "prod" is active),
 * so it never touches a production PostgreSQL database.
 */
@Component
@Profile("!prod")
@RequiredArgsConstructor
@Slf4j
public class DatabaseSeeder implements CommandLineRunner {

    private final EventRepository eventRepository;
    private final SeatRepository  seatRepository;
    private final TmdbSyncService tmdbSyncService;

    @Override
    @Transactional
    public void run(String... args) {
        if (eventRepository.count() > 0) {
            log.info("Clearing old dummy events to fetch fresh TMDB movies...");
            eventRepository.deleteAll();
        }

        log.info("Seeding demo events from TMDB…");
        List<Event> movies = tmdbSyncService.fetchNowPlaying();
        
        if (movies.isEmpty()) {
            log.warn("No movies fetched from TMDB. Falling back to hardcoded demo events.");
            seed("Cricket World Cup Final",
                 "ICC Cricket World Cup 2025 Final Match",
                 "Wankhede Stadium, Mumbai",
                 30, 100, new BigDecimal("2500.00"));

            seed("Coldplay India Tour",
                 "Music of the Spheres World Tour",
                 "DY Patil Stadium, Navi Mumbai",
                 15, 50,  new BigDecimal("8000.00"));

            seed("Tech Summit 2025",
                 "Annual technology conference",
                 "Bangalore International Centre",
                 7, 200,  new BigDecimal("500.00"));
            return;
        }

        for (Event movie : movies) {
            Event savedEvent = eventRepository.save(movie);
            int seatCount = movie.getTotalSeats();
            
            int seatsPerRow = 20;
            char[] rows = {'A', 'B', 'C', 'D', 'E'};
            List<Seat> seats = new ArrayList<>();
            for (char row : rows) {
                for (int i = 1; i <= seatsPerRow; i++) {
                    seats.add(Seat.builder()
                            .event(savedEvent)
                            .seatNumber(row + String.valueOf(i))
                            .section("Main")
                            .seatType(Seat.SeatType.STANDARD)
                            .status(Seat.SeatStatus.AVAILABLE)
                            .build());
                }
            }
            seatRepository.saveAll(seats);
            log.info("  ✓ {} – {} seats", savedEvent.getName(), seatCount);
        }

        log.info("Demo seed complete.");
    }

    private void seed(String name, String description, String venue,
                      int daysFromNow, int seatCount, BigDecimal price) {

        Event event = Event.builder()
                .name(name)
                .description(description)
                .venue(venue)
                .eventDate(Instant.now().plus(daysFromNow, ChronoUnit.DAYS))
                .totalSeats(seatCount)
                .availableSeats(seatCount)
                .price(price)
                .status(Event.EventStatus.ACTIVE)
                .build();
        event = eventRepository.save(event);

        List<Seat> seats = new ArrayList<>(seatCount);
        for (int i = 1; i <= seatCount; i++) {
            seats.add(Seat.builder()
                    .event(event)
                    .seatNumber("A" + i)
                    .section("Main")
                    .seatType(Seat.SeatType.STANDARD)
                    .status(Seat.SeatStatus.AVAILABLE)
                    .build());
        }
        seatRepository.saveAll(seats);
        log.info("  ✓ {} – {} seats", name, seatCount);
    }
}
