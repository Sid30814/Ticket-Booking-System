package com.tbs.ticketbooking.service.impl;

import com.tbs.ticketbooking.dto.BookingDto;
import com.tbs.ticketbooking.entity.*;
import com.tbs.ticketbooking.exception.BookingException;
import com.tbs.ticketbooking.repository.*;
import com.tbs.ticketbooking.service.BookingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Core booking service.
 *
 * Concurrency strategy (3 layers):
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ L1 – Redisson distributed lock  (per event, 30s lease)              │
 * │      Prevents concurrent seat-hold attempts for the SAME event.     │
 * │ L2 – DB pessimistic write lock  (SELECT … FOR UPDATE on seat rows)  │
 * │      Belt-and-suspenders inside the lock critical section.          │
 * │ L3 – JPA @Version optimistic lock on Seat entity                    │
 * │      Catches any race that bypasses L1+L2 (e.g. direct DB writes).  │
 * └──────────────────────────────────────────────────────────────────────┘
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BookingServiceImpl implements BookingService {

    private static final String SEAT_LOCK_PREFIX = "seat_lock:event:";
    private static final int    LOCK_WAIT_SECONDS  = 5;
    private static final int    LOCK_LEASE_SECONDS = 30;

    private final BookingRepository  bookingRepository;
    private final SeatRepository     seatRepository;
    private final EventRepository    eventRepository;
    private final UserRepository     userRepository;
    private final RedissonClient     redissonClient;

    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private BookingServiceImpl self;

    @Value("${booking.reservation.ttl-minutes}")
    private int reservationTtlMinutes;

    @Value("${booking.payment.timeout-minutes}")
    private int paymentTimeoutMinutes;

    // ────────────────────────────────────────────────────────────────
    // RESERVE SEATS
    // ────────────────────────────────────────────────────────────────

    @Override
    public BookingDto.BookingResponse reserveSeats(UUID userId,
                                                   BookingDto.ReservationRequest request) {

        String lockKey = SEAT_LOCK_PREFIX + request.getEventId();
        RLock lock = redissonClient.getLock(lockKey);
        boolean acquired = false;

        try {
            acquired = lock.tryLock(LOCK_WAIT_SECONDS, LOCK_LEASE_SECONDS, TimeUnit.SECONDS);
            if (!acquired) {
                throw BookingException.lockAcquisitionFailed();
            }
            log.debug("Distributed lock acquired: {} by user {}", lockKey, userId);
            return self.doReserveSeats(userId, request);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw BookingException.lockAcquisitionFailed();
        } finally {
            if (acquired && lock.isHeldByCurrentThread()) {
                lock.unlock();
                log.debug("Distributed lock released: {}", lockKey);
            }
        }
    }

    /**
     * Runs inside the distributed lock.
     * Uses a new transaction so DB locks are released promptly after commit.
     */
    @Transactional
    public BookingDto.BookingResponse doReserveSeats(UUID userId,
                                                        BookingDto.ReservationRequest request) {

        User  user  = userRepository.findById(userId)
            .orElseThrow(() -> BookingException.notFound("User", userId));
        Event event = eventRepository.findById(request.getEventId())
            .orElseThrow(() -> BookingException.notFound("Event", request.getEventId()));

        if (event.getStatus() != Event.EventStatus.ACTIVE) {
            throw new BookingException("Event is not available for booking",
                org.springframework.http.HttpStatus.BAD_REQUEST);
        }

        List<UUID> requestedIds = request.getSeatIds();

        // L2: Acquire DB-level pessimistic write locks on the requested seat rows
        List<Seat> seats = seatRepository.findByIdsWithLock(requestedIds);

        if (seats.size() != requestedIds.size()) {
            throw BookingException.notFound("One or more seats", requestedIds);
        }

        // Validate all seats belong to this event and are AVAILABLE
        List<Seat> unavailable = seats.stream()
            .filter(s -> !s.getEvent().getId().equals(event.getId())
                      || s.getStatus() != Seat.SeatStatus.AVAILABLE)
            .toList();

        if (!unavailable.isEmpty()) {
            String detail = unavailable.stream()
                .map(s -> s.getSeatNumber() + " [" + s.getStatus() + "]")
                .collect(Collectors.joining(", "));
            throw BookingException.seatUnavailable(detail);
        }

        // Mark seats as RESERVED
        seats.forEach(s -> s.setStatus(Seat.SeatStatus.RESERVED));
        seatRepository.saveAll(seats);

        // Decrement event available seats
        event.setAvailableSeats(event.getAvailableSeats() - seats.size());
        if (event.getAvailableSeats() == 0) {
            event.setStatus(Event.EventStatus.SOLD_OUT);
        }
        eventRepository.save(event);

        // Calculate total
        BigDecimal total = event.getPrice().multiply(BigDecimal.valueOf(seats.size()));

        // Create PENDING booking with TTL
        Booking booking = Booking.builder()
            .user(user)
            .event(event)
            .status(Booking.BookingStatus.PENDING)
            .totalAmount(total)
            .seats(seats)
            .expiresAt(Instant.now().plus(reservationTtlMinutes, ChronoUnit.MINUTES))
            .build();

        booking = bookingRepository.save(booking);
        log.info("Reservation created: bookingId={} userId={} eventId={} seats={}",
            booking.getId(), userId, event.getId(), requestedIds.size());

        return toResponse(booking);
    }

    // ────────────────────────────────────────────────────────────────
    // CONFIRM PAYMENT
    // ────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public BookingDto.BookingResponse confirmPayment(UUID userId,
                                                     BookingDto.PaymentRequest request) {

        Booking booking = bookingRepository.findByIdAndUserId(request.getBookingId(), userId)
            .orElseThrow(() -> BookingException.notFound("Booking", request.getBookingId()));

        if (booking.getStatus() != Booking.BookingStatus.PENDING) {
            throw new BookingException(
                "Booking is not in PENDING state: " + booking.getStatus(),
                org.springframework.http.HttpStatus.BAD_REQUEST);
        }

        // Payment timeout check
        if (booking.getExpiresAt() != null && Instant.now().isAfter(booking.getExpiresAt())) {
            // Release seats
            releaseBookingSeats(booking);
            booking.setStatus(Booking.BookingStatus.CANCELLED);
            booking.setCancelledAt(Instant.now());
            bookingRepository.save(booking);
            throw BookingException.paymentTimeout();
        }

        // Simulate payment gateway call (replace with real gateway integration)
        boolean paymentSuccess = processPayment(request.getPaymentRef(), booking.getTotalAmount());
        if (!paymentSuccess) {
            booking.setStatus(Booking.BookingStatus.FAILED);
            bookingRepository.save(booking);
            // Seats stay RESERVED until TTL scheduler releases them
            throw new BookingException("Payment processing failed",
                org.springframework.http.HttpStatus.PAYMENT_REQUIRED);
        }

        // Confirm booking
        booking.getSeats().forEach(s -> s.setStatus(Seat.SeatStatus.BOOKED));
        seatRepository.saveAll(booking.getSeats());

        booking.setStatus(Booking.BookingStatus.CONFIRMED);
        booking.setPaymentRef(request.getPaymentRef());
        booking.setConfirmedAt(Instant.now());
        booking.setExpiresAt(null);
        bookingRepository.save(booking);

        log.info("Payment confirmed: bookingId={} paymentRef={}", booking.getId(), request.getPaymentRef());
        return toResponse(booking);
    }

    // ────────────────────────────────────────────────────────────────
    // CANCEL BOOKING
    // ────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public BookingDto.BookingResponse cancelBooking(UUID userId, UUID bookingId) {
        Booking booking = bookingRepository.findByIdAndUserId(bookingId, userId)
            .orElseThrow(() -> BookingException.notFound("Booking", bookingId));

        if (booking.getStatus() == Booking.BookingStatus.CONFIRMED) {
            throw new BookingException("Confirmed bookings cannot be cancelled via this endpoint. Contact support.",
                org.springframework.http.HttpStatus.BAD_REQUEST);
        }
        if (booking.getStatus() == Booking.BookingStatus.CANCELLED) {
            throw new BookingException("Booking is already cancelled.",
                org.springframework.http.HttpStatus.BAD_REQUEST);
        }

        releaseBookingSeats(booking);
        booking.setStatus(Booking.BookingStatus.CANCELLED);
        booking.setCancelledAt(Instant.now());
        bookingRepository.save(booking);

        log.info("Booking cancelled: bookingId={} userId={}", bookingId, userId);
        return toResponse(booking);
    }

    // ────────────────────────────────────────────────────────────────
    // QUERIES
    // ────────────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public Page<BookingDto.BookingResponse> getUserBookings(UUID userId, Pageable pageable) {
        return bookingRepository.findByUserId(userId, pageable)
            .map(this::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public BookingDto.BookingResponse getBookingById(UUID userId, UUID bookingId) {
        Booking booking = bookingRepository.findByIdAndUserId(bookingId, userId)
            .orElseThrow(() -> BookingException.notFound("Booking", bookingId));
        return toResponse(booking);
    }

    // ────────────────────────────────────────────────────────────────
    // INTERNAL HELPERS
    // ────────────────────────────────────────────────────────────────

    /** Release RESERVED seats back to AVAILABLE and restore event counter. */
    void releaseBookingSeats(Booking booking) {
        List<Seat> seats = booking.getSeats();
        seats.stream()
            .filter(s -> s.getStatus() == Seat.SeatStatus.RESERVED)
            .forEach(s -> s.setStatus(Seat.SeatStatus.AVAILABLE));
        seatRepository.saveAll(seats);

        Event event = booking.getEvent();
        long released = seats.stream()
            .filter(s -> s.getStatus() == Seat.SeatStatus.AVAILABLE).count();
        event.setAvailableSeats((int)(event.getAvailableSeats() + released));
        if (event.getStatus() == Event.EventStatus.SOLD_OUT && event.getAvailableSeats() > 0) {
            event.setStatus(Event.EventStatus.ACTIVE);
        }
        eventRepository.save(event);
    }

    /** Stub — replace with Stripe / Razorpay / PayU SDK call. */
    private boolean processPayment(String paymentRef, BigDecimal amount) {
        return paymentRef != null && !paymentRef.isBlank();
    }

    private BookingDto.BookingResponse toResponse(Booking b) {
        BookingDto.BookingResponse resp = new BookingDto.BookingResponse();
        resp.setId(b.getId());
        resp.setEventId(b.getEvent().getId());
        resp.setEventName(b.getEvent().getName());
        resp.setStatus(b.getStatus().name());
        resp.setTotalAmount(b.getTotalAmount());
        resp.setExpiresAt(b.getExpiresAt());
        resp.setConfirmedAt(b.getConfirmedAt());
        resp.setSeats(b.getSeats().stream().map(s -> {
            BookingDto.SeatInfo si = new BookingDto.SeatInfo();
            si.setId(s.getId());
            si.setSeatNumber(s.getSeatNumber());
            si.setSection(s.getSection());
            si.setSeatType(s.getSeatType().name());
            si.setStatus(s.getStatus().name());
            return si;
        }).toList());
        return resp;
    }
}
