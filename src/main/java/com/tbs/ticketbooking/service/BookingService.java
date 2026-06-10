package com.tbs.ticketbooking.service;

import com.tbs.ticketbooking.dto.BookingDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.UUID;

public interface BookingService {

    /**
     * Reserve seats with a TTL-based hold.
     * Uses a Redisson distributed lock per event to prevent double-booking.
     */
    BookingDto.BookingResponse reserveSeats(UUID userId, BookingDto.ReservationRequest request);

    /**
     * Confirm payment. Transitions booking PENDING → CONFIRMED.
     * Fails with GONE if the payment window has expired.
     */
    BookingDto.BookingResponse confirmPayment(UUID userId, BookingDto.PaymentRequest request);

    /**
     * Cancel a booking. Releases seats back to AVAILABLE.
     */
    BookingDto.BookingResponse cancelBooking(UUID userId, UUID bookingId);

    /**
     * Get all bookings for the authenticated user.
     */
    Page<BookingDto.BookingResponse> getUserBookings(UUID userId, Pageable pageable);

    /**
     * Get a specific booking by ID (user must own the booking).
     */
    BookingDto.BookingResponse getBookingById(UUID userId, UUID bookingId);
}
