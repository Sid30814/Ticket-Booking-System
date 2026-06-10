package com.tbs.ticketbooking.service.impl;

import com.tbs.ticketbooking.entity.Booking;
import com.tbs.ticketbooking.entity.Seat;
import com.tbs.ticketbooking.repository.BookingRepository;
import com.tbs.ticketbooking.repository.SeatRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Scheduled task that runs every minute to release seat holds
 * whose TTL has expired (PENDING bookings past their expiresAt).
 *
 * This is the server-side guarantee that prevents ghost reservations
 * in case the client never completes payment.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class BookingExpiryScheduler {

    private final BookingRepository bookingRepository;
    private final SeatRepository    seatRepository;

    @Scheduled(fixedRate = 60_000)  // Every 60 seconds
    @Transactional
    public void releaseExpiredReservations() {
        List<Booking> expired = bookingRepository.findExpiredPendingBookings(Instant.now());
        if (expired.isEmpty()) return;

        log.info("Releasing {} expired reservation(s)", expired.size());

        for (Booking booking : expired) {
            // Return all RESERVED seats to AVAILABLE
            List<Seat> seatsToRelease = booking.getSeats().stream()
                .filter(s -> s.getStatus() == Seat.SeatStatus.RESERVED)
                .peek(s -> s.setStatus(Seat.SeatStatus.AVAILABLE))
                .collect(Collectors.toList());

            if (!seatsToRelease.isEmpty()) {
                seatRepository.saveAll(seatsToRelease);

                // Restore event available count
                var event = booking.getEvent();
                event.setAvailableSeats(event.getAvailableSeats() + seatsToRelease.size());
                if (event.getStatus() == com.tbs.ticketbooking.entity.Event.EventStatus.SOLD_OUT) {
                    event.setStatus(com.tbs.ticketbooking.entity.Event.EventStatus.ACTIVE);
                }
            }

            booking.setStatus(Booking.BookingStatus.CANCELLED);
            booking.setCancelledAt(Instant.now());
        }

        List<UUID> expiredIds = expired.stream().map(Booking::getId).toList();
        bookingRepository.bulkUpdateStatus(expiredIds, Booking.BookingStatus.CANCELLED, Instant.now());

        log.info("Expired seat holds released for booking IDs: {}", expiredIds);
    }
}
