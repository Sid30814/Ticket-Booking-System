package com.tbs.ticketbooking.service.impl;

import com.tbs.ticketbooking.dto.BookingDto;
import com.tbs.ticketbooking.entity.*;
import com.tbs.ticketbooking.exception.BookingException;
import com.tbs.ticketbooking.repository.*;
import com.tbs.ticketbooking.service.BookingService;
import com.tbs.ticketbooking.service.payment.PaymentGateway;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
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
 * Concurrency strategy:
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ L1 – Redisson distributed lock  (per event, 30s lease)              │
 * │      Serializes seat-hold attempts for the SAME event across nodes. │
 * │ L2 – DB pessimistic write locks (SELECT … FOR UPDATE)               │
 * │      • seats being reserved  • the event row (seat counter)         │
 * │      • the booking row for every state change (pay/cancel/expire)   │
 * │ L3 – JPA @Version optimistic lock on Seat and Booking               │
 * │      Catches any write that bypasses L1+L2 (e.g. direct DB writes). │
 * └──────────────────────────────────────────────────────────────────────┘
 *
 * Lock order is always booking → event → seats (seats sorted by id),
 * so two transactions can never wait on each other in a cycle (no deadlocks).
 *
 * Methods that persist a state change and THEN report it as an error
 * (expired hold, bad signature) use noRollbackFor so the change is kept.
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
    private final PaymentGateway     paymentGateway;

    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private BookingServiceImpl self;

    @Value("${booking.reservation.ttl-minutes}")
    private int reservationTtlMinutes;

    @Value("${payment.currency:INR}")
    private String currency;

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
            // Through the proxy so the transaction COMMITS before the lock is released.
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

    /** Runs inside the distributed lock, in its own transaction. */
    @Transactional
    public BookingDto.BookingResponse doReserveSeats(UUID userId,
                                                     BookingDto.ReservationRequest request) {

        User user = userRepository.findById(userId)
            .orElseThrow(() -> BookingException.notFound("User", userId));

        // L2: lock the event row first (protects the available_seats counter)
        Event event = eventRepository.findByIdForUpdate(request.getEventId())
            .orElseThrow(() -> BookingException.notFound("Event", request.getEventId()));

        if (event.getStatus() != Event.EventStatus.ACTIVE) {
            throw new BookingException("Event is not available for booking", HttpStatus.BAD_REQUEST);
        }

        List<UUID> requestedIds = request.getSeatIds().stream().distinct().toList();

        // L2: lock the requested seat rows (sorted by id)
        List<Seat> seats = seatRepository.findByIdsWithLock(requestedIds);

        if (seats.size() != requestedIds.size()) {
            throw BookingException.notFound("One or more seats", requestedIds);
        }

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

        seats.forEach(s -> s.setStatus(Seat.SeatStatus.RESERVED));
        seatRepository.saveAll(seats);

        event.setAvailableSeats(event.getAvailableSeats() - seats.size());
        if (event.getAvailableSeats() == 0) {
            event.setStatus(Event.EventStatus.SOLD_OUT);
        }
        eventRepository.save(event);

        BigDecimal total = event.getPrice().multiply(BigDecimal.valueOf(seats.size()));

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
            booking.getId(), userId, event.getId(), seats.size());

        return toResponse(booking);
    }

    // ────────────────────────────────────────────────────────────────
    // PAYMENT
    // ────────────────────────────────────────────────────────────────

    @Override
    @Transactional(noRollbackFor = BookingException.class)
    public BookingDto.PaymentOrderResponse createPaymentOrder(UUID userId, UUID bookingId) {
        Booking booking = lockOwnedBooking(bookingId, userId);

        if (booking.getStatus() != Booking.BookingStatus.PENDING) {
            throw new BookingException("Booking is not awaiting payment: " + booking.getStatus(),
                HttpStatus.CONFLICT);
        }
        if (isExpired(booking)) {
            releaseAndClose(booking, Booking.BookingStatus.CANCELLED);
            throw BookingException.paymentTimeout();
        }

        // Idempotent: a double-click returns the same gateway order
        if (booking.getPaymentOrderId() == null) {
            PaymentGateway.GatewayOrder order =
                paymentGateway.createOrder(booking.getId(), booking.getTotalAmount(), currency);
            booking.setPaymentOrderId(order.orderId());
            bookingRepository.save(booking);
            log.info("Payment order created: bookingId={} orderId={} provider={}",
                booking.getId(), order.orderId(), paymentGateway.provider());
        }

        BookingDto.PaymentOrderResponse resp = new BookingDto.PaymentOrderResponse();
        resp.setBookingId(booking.getId());
        resp.setProvider(paymentGateway.provider());
        resp.setKeyId(paymentGateway.publicKeyId());
        resp.setOrderId(booking.getPaymentOrderId());
        resp.setAmount(PaymentGateway.toMinorUnits(booking.getTotalAmount()));
        resp.setCurrency(currency);
        resp.setExpiresAt(booking.getExpiresAt());
        return resp;
    }

    @Override
    @Transactional(noRollbackFor = BookingException.class)
    public BookingDto.BookingResponse confirmPayment(UUID userId, BookingDto.PaymentRequest request) {
        Booking booking = lockOwnedBooking(request.getBookingId(), userId);

        if (booking.getPaymentOrderId() == null
                || !booking.getPaymentOrderId().equals(request.getOrderId())) {
            throw new BookingException("Payment order does not belong to this booking",
                HttpStatus.BAD_REQUEST);
        }

        if (!paymentGateway.verifyPaymentSignature(
                request.getOrderId(), request.getPaymentId(), request.getSignature())) {
            log.warn("Invalid payment signature: bookingId={} paymentId={}",
                booking.getId(), request.getPaymentId());
            if (booking.getStatus() == Booking.BookingStatus.PENDING) {
                // Release immediately — previously these seats stayed RESERVED forever
                releaseAndClose(booking, Booking.BookingStatus.FAILED);
            }
            throw new BookingException("Payment verification failed", HttpStatus.PAYMENT_REQUIRED);
        }

        return toResponse(settleVerifiedPayment(booking, request.getPaymentId()));
    }

    @Override
    @Transactional(noRollbackFor = BookingException.class)
    public void confirmPaymentFromWebhook(String orderId, String paymentId) {
        Booking booking = bookingRepository.findByPaymentOrderIdForUpdate(orderId).orElse(null);
        if (booking == null) {
            log.warn("Webhook for unknown order {} (payment {}) — ignored", orderId, paymentId);
            return;
        }
        settleVerifiedPayment(booking, paymentId);
    }

    /**
     * Apply a payment whose authenticity is already proven. Caller holds the booking row lock,
     * so client callback and webhook can race safely — exactly one confirms, the other is a no-op.
     */
    private Booking settleVerifiedPayment(Booking booking, String paymentId) {
        switch (booking.getStatus()) {
            case CONFIRMED -> {
                if (paymentId.equals(booking.getPaymentRef())) {
                    return booking;   // idempotent repeat (double submit / webhook after callback)
                }
                log.error("REFUND REQUIRED: payment {} received for booking {} already paid by {}",
                    paymentId, booking.getId(), booking.getPaymentRef());
                throw new BookingException("Booking was already paid with a different payment",
                    HttpStatus.CONFLICT);
            }
            case CANCELLED, FAILED -> {
                log.error("REFUND REQUIRED: payment {} received for booking {} in state {}",
                    paymentId, booking.getId(), booking.getStatus());
                throw new BookingException(
                    "Booking is no longer active (" + booking.getStatus() + "). Payment will be refunded.",
                    HttpStatus.CONFLICT);
            }
            case PENDING -> { /* continue below */ }
        }

        if (isExpired(booking)) {
            releaseAndClose(booking, Booking.BookingStatus.CANCELLED);
            log.error("REFUND REQUIRED: payment {} arrived after hold expired for booking {}",
                paymentId, booking.getId());
            throw BookingException.paymentTimeout();
        }

        booking.getSeats().forEach(s -> s.setStatus(Seat.SeatStatus.BOOKED));
        seatRepository.saveAll(booking.getSeats());

        booking.setStatus(Booking.BookingStatus.CONFIRMED);
        booking.setPaymentRef(paymentId);
        booking.setConfirmedAt(Instant.now());
        booking.setExpiresAt(null);
        bookingRepository.save(booking);

        log.info("Payment confirmed: bookingId={} paymentId={}", booking.getId(), paymentId);
        return booking;
    }

    // ────────────────────────────────────────────────────────────────
    // CANCEL / EXPIRE
    // ────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public BookingDto.BookingResponse cancelBooking(UUID userId, UUID bookingId) {
        Booking booking = lockOwnedBooking(bookingId, userId);

        switch (booking.getStatus()) {
            case CONFIRMED -> throw new BookingException(
                "Confirmed bookings cannot be cancelled via this endpoint. Contact support.",
                HttpStatus.BAD_REQUEST);
            case CANCELLED, FAILED -> throw new BookingException(
                "Booking is already closed: " + booking.getStatus(), HttpStatus.BAD_REQUEST);
            case PENDING -> releaseAndClose(booking, Booking.BookingStatus.CANCELLED);
        }

        log.info("Booking cancelled: bookingId={} userId={}", bookingId, userId);
        return toResponse(booking);
    }

    @Override
    @Transactional
    public boolean expireReservation(UUID bookingId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId).orElse(null);
        // Re-check under the lock: it may have been paid or cancelled since the scheduler's query
        if (booking == null
                || booking.getStatus() != Booking.BookingStatus.PENDING
                || !isExpired(booking)) {
            return false;
        }
        releaseAndClose(booking, Booking.BookingStatus.CANCELLED);
        log.info("Reservation expired: bookingId={}", bookingId);
        return true;
    }

    // ────────────────────────────────────────────────────────────────
    // QUERIES
    // ────────────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public Page<BookingDto.BookingResponse> getUserBookings(UUID userId, Pageable pageable) {
        return bookingRepository.findByUserId(userId, pageable).map(this::toResponse);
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

    /** SELECT … FOR UPDATE on the booking, then ownership check. */
    private Booking lockOwnedBooking(UUID bookingId, UUID userId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow(() -> BookingException.notFound("Booking", bookingId));
        if (!booking.getUser().getId().equals(userId)) {
            throw BookingException.notFound("Booking", bookingId);   // don't reveal it exists
        }
        return booking;
    }

    private static boolean isExpired(Booking booking) {
        return booking.getExpiresAt() != null && Instant.now().isAfter(booking.getExpiresAt());
    }

    /**
     * Return RESERVED seats to AVAILABLE, restore the event counter, close the booking.
     * Caller must hold the booking row lock; this takes the event row lock next.
     */
    void releaseAndClose(Booking booking, Booking.BookingStatus finalStatus) {
        Event event = eventRepository.findByIdForUpdate(booking.getEvent().getId())
            .orElseThrow(() -> BookingException.notFound("Event", booking.getEvent().getId()));

        List<Seat> released = booking.getSeats().stream()
            .filter(s -> s.getStatus() == Seat.SeatStatus.RESERVED)
            .toList();
        released.forEach(s -> s.setStatus(Seat.SeatStatus.AVAILABLE));
        seatRepository.saveAll(released);

        if (!released.isEmpty()) {
            event.setAvailableSeats(event.getAvailableSeats() + released.size());
            if (event.getStatus() == Event.EventStatus.SOLD_OUT && event.getAvailableSeats() > 0) {
                event.setStatus(Event.EventStatus.ACTIVE);
            }
            eventRepository.save(event);
        }

        booking.setStatus(finalStatus);
        booking.setCancelledAt(Instant.now());
        booking.setExpiresAt(null);
        bookingRepository.save(booking);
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
        resp.setPaymentOrderId(b.getPaymentOrderId());
        resp.setPaymentRef(b.getPaymentRef());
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
