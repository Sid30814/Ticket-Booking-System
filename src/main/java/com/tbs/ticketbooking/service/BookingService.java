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
     * Create (or return the existing) payment-gateway order for a PENDING booking.
     * The amount comes from the booking, never from the client.
     */
    BookingDto.PaymentOrderResponse createPaymentOrder(UUID userId, UUID bookingId);

    /**
     * Verify the gateway signature and transition PENDING → CONFIRMED.
     * Idempotent: repeating the same verified payment returns the confirmed booking.
     * Fails with GONE if the hold expired, PAYMENT_REQUIRED if the signature is invalid.
     */
    BookingDto.BookingResponse confirmPayment(UUID userId, BookingDto.PaymentRequest request);

    /**
     * Webhook path: gateway reports a captured payment for an order.
     * Same locking + idempotency as {@link #confirmPayment}.
     */
    void confirmPaymentFromWebhook(String orderId, String paymentId);

    /**
     * Cancel a booking. Releases seats back to AVAILABLE.
     */
    BookingDto.BookingResponse cancelBooking(UUID userId, UUID bookingId);

    /**
     * Release the seats of a PENDING booking whose hold has expired.
     * No-op if the booking was paid/cancelled in the meantime. Used by the scheduler.
     *
     * @return true if the booking was expired by this call
     */
    boolean expireReservation(UUID bookingId);

    /**
     * Get all bookings for the authenticated user.
     */
    Page<BookingDto.BookingResponse> getUserBookings(UUID userId, Pageable pageable);

    /**
     * Get a specific booking by ID (user must own the booking).
     */
    BookingDto.BookingResponse getBookingById(UUID userId, UUID bookingId);
}
