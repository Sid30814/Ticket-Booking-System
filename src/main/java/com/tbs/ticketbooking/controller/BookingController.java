package com.tbs.ticketbooking.controller;

import com.tbs.ticketbooking.dto.BookingDto;
import com.tbs.ticketbooking.entity.User;
import com.tbs.ticketbooking.repository.UserRepository;
import com.tbs.ticketbooking.service.BookingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/bookings")
@RequiredArgsConstructor
public class BookingController {

    private final BookingService  bookingService;
    private final UserRepository  userRepository;

    /**
     * POST /api/bookings/reserve
     * Hold seats for a short TTL window. Returns booking ID + expiry time.
     */
    @PostMapping("/reserve")
    public ResponseEntity<BookingDto.BookingResponse> reserve(
            @AuthenticationPrincipal UserDetails principal,
            @Valid @RequestBody BookingDto.ReservationRequest request) {
        UUID userId = resolveUserId(principal);
        BookingDto.BookingResponse response = bookingService.reserveSeats(userId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * POST /api/bookings/{id}/payment-order
     * Create the gateway order (amount decided server-side). Idempotent.
     */
    @PostMapping("/{id}/payment-order")
    public ResponseEntity<BookingDto.PaymentOrderResponse> createPaymentOrder(
            @AuthenticationPrincipal UserDetails principal,
            @PathVariable UUID id) {
        UUID userId = resolveUserId(principal);
        return ResponseEntity.ok(bookingService.createPaymentOrder(userId, id));
    }

    /**
     * POST /api/bookings/pay
     * Verify the gateway signature and confirm the booking.
     */
    @PostMapping("/pay")
    public ResponseEntity<BookingDto.BookingResponse> pay(
            @AuthenticationPrincipal UserDetails principal,
            @Valid @RequestBody BookingDto.PaymentRequest request) {
        UUID userId = resolveUserId(principal);
        return ResponseEntity.ok(bookingService.confirmPayment(userId, request));
    }

    /**
     * DELETE /api/bookings/{id}
     * Cancel a PENDING booking and release seats.
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<BookingDto.BookingResponse> cancel(
            @AuthenticationPrincipal UserDetails principal,
            @PathVariable UUID id) {
        UUID userId = resolveUserId(principal);
        return ResponseEntity.ok(bookingService.cancelBooking(userId, id));
    }

    /**
     * GET /api/bookings — list authenticated user's bookings
     */
    @GetMapping
    public ResponseEntity<Page<BookingDto.BookingResponse>> myBookings(
            @AuthenticationPrincipal UserDetails principal,
            @RequestParam(defaultValue = "0")  int page,
            @RequestParam(defaultValue = "10") int size) {
        UUID userId = resolveUserId(principal);
        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        return ResponseEntity.ok(bookingService.getUserBookings(userId, pageable));
    }

    /**
     * GET /api/bookings/{id}
     */
    @GetMapping("/{id}")
    public ResponseEntity<BookingDto.BookingResponse> getBooking(
            @AuthenticationPrincipal UserDetails principal,
            @PathVariable UUID id) {
        UUID userId = resolveUserId(principal);
        return ResponseEntity.ok(bookingService.getBookingById(userId, id));
    }

    private UUID resolveUserId(UserDetails principal) {
        return userRepository.findByUsername(principal.getUsername())
            .map(User::getId)
            .orElseThrow(() -> new IllegalStateException("Authenticated user not found in DB"));
    }
}
