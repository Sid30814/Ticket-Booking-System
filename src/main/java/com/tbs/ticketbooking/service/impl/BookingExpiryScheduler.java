package com.tbs.ticketbooking.service.impl;

import com.tbs.ticketbooking.repository.BookingRepository;
import com.tbs.ticketbooking.service.BookingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Releases seat holds whose TTL has expired (PENDING bookings past expiresAt).
 *
 * Each booking is expired in its OWN transaction via BookingService, which takes
 * the booking row lock and re-checks the status. So if a payment lands at the same
 * moment, exactly one of them wins and seats/counters stay consistent.
 * Safe to run on several app instances at once for the same reason.
 */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "booking.expiry.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class BookingExpiryScheduler {

    private final BookingRepository bookingRepository;
    private final BookingService    bookingService;

    @Scheduled(fixedRateString = "${booking.expiry.interval-ms:60000}")
    public void releaseExpiredReservations() {
        List<UUID> candidates = bookingRepository.findExpiredPendingBookingIds(Instant.now());
        if (candidates.isEmpty()) return;

        int expired = 0;
        for (UUID id : candidates) {
            try {
                if (bookingService.expireReservation(id)) expired++;
            } catch (Exception e) {
                // One bad row must not stop the rest; it will be retried next run
                log.warn("Failed to expire booking {}: {}", id, e.getMessage());
            }
        }
        log.info("Expiry run: {} candidate(s), {} expired", candidates.size(), expired);
    }
}
