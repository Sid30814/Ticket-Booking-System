package com.tbs.ticketbooking.service;

import com.tbs.ticketbooking.dto.BookingDto;
import com.tbs.ticketbooking.entity.*;
import com.tbs.ticketbooking.exception.BookingException;
import com.tbs.ticketbooking.repository.*;
import com.tbs.ticketbooking.service.impl.BookingServiceImpl;
import com.tbs.ticketbooking.service.payment.MockPaymentGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingServiceImplTest {

    @Mock private BookingRepository bookingRepository;
    @Mock private SeatRepository seatRepository;
    @Mock private EventRepository eventRepository;
    @Mock private UserRepository userRepository;
    @Mock private RedissonClient redissonClient;
    @Mock private RLock rLock;

    private final MockPaymentGateway gateway = new MockPaymentGateway("unit-secret");
    private BookingServiceImpl bookingService;

    private UUID userId, eventId, seatId;
    private User user;
    private Event event;
    private Seat seat;

    @BeforeEach
    void setUp() {
        bookingService = new BookingServiceImpl(bookingRepository, seatRepository, eventRepository,
            userRepository, redissonClient, gateway);

        userId = UUID.randomUUID();
        eventId = UUID.randomUUID();
        seatId = UUID.randomUUID();

        user = User.builder().id(userId).username("john_doe").email("john@example.com")
            .role(User.Role.USER).build();

        event = Event.builder().id(eventId).name("Rock Concert").venue("Arena")
            .price(BigDecimal.valueOf(100.00)).status(Event.EventStatus.ACTIVE)
            .availableSeats(10).totalSeats(10).build();

        seat = Seat.builder().id(seatId).event(event).seatNumber("A1").section("Front")
            .seatType(Seat.SeatType.STANDARD).status(Seat.SeatStatus.AVAILABLE).build();

        ReflectionTestUtils.setField(bookingService, "reservationTtlMinutes", 10);
        ReflectionTestUtils.setField(bookingService, "currency", "INR");
        ReflectionTestUtils.setField(bookingService, "self", bookingService);
    }

    private Booking pendingBooking(Instant expiresAt, String orderId) {
        seat.setStatus(Seat.SeatStatus.RESERVED);
        return Booking.builder().id(UUID.randomUUID()).user(user).event(event)
            .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.valueOf(100.00))
            .seats(List.of(seat)).expiresAt(expiresAt).paymentOrderId(orderId).build();
    }

    private BookingDto.PaymentRequest signedPayment(Booking b) {
        var p = gateway.simulateSuccessfulPayment(b.getPaymentOrderId());
        var req = new BookingDto.PaymentRequest();
        req.setBookingId(b.getId());
        req.setOrderId(p.razorpay_order_id());
        req.setPaymentId(p.razorpay_payment_id());
        req.setSignature(p.razorpay_signature());
        return req;
    }

    // ── Reserve ──────────────────────────────────────────────────

    @Test
    void reserveSeats_success() throws InterruptedException {
        var request = new BookingDto.ReservationRequest();
        request.setEventId(eventId);
        request.setSeatIds(List.of(seatId));

        when(redissonClient.getLock(anyString())).thenReturn(rLock);
        when(rLock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(eventRepository.findByIdForUpdate(eventId)).thenReturn(Optional.of(event));
        when(seatRepository.findByIdsWithLock(List.of(seatId))).thenReturn(List.of(seat));
        when(bookingRepository.save(any(Booking.class))).thenAnswer(inv -> {
            Booking b = inv.getArgument(0);
            b.setId(UUID.randomUUID());
            return b;
        });

        var response = bookingService.reserveSeats(userId, request);

        assertThat(response.getStatus()).isEqualTo("PENDING");
        assertThat(response.getTotalAmount()).isEqualByComparingTo("100.00");
        assertThat(seat.getStatus()).isEqualTo(Seat.SeatStatus.RESERVED);
        assertThat(event.getAvailableSeats()).isEqualTo(9);
        verify(eventRepository).findByIdForUpdate(eventId);   // event row locked
        verify(rLock).unlock();
    }

    @Test
    void reserveSeats_lockAcquisitionFailed() throws InterruptedException {
        var request = new BookingDto.ReservationRequest();
        request.setEventId(eventId);
        request.setSeatIds(List.of(seatId));

        when(redissonClient.getLock(anyString())).thenReturn(rLock);
        when(rLock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(false);

        assertThatThrownBy(() -> bookingService.reserveSeats(userId, request))
            .isInstanceOf(BookingException.class)
            .hasMessageContaining("System is busy processing another reservation");
        verify(rLock, never()).unlock();
    }

    // ── Payment order ────────────────────────────────────────────

    @Test
    void createPaymentOrder_createsOnce_thenIdempotent() {
        Booking b = pendingBooking(Instant.now().plus(5, ChronoUnit.MINUTES), null);
        when(bookingRepository.findByIdForUpdate(b.getId())).thenReturn(Optional.of(b));

        var first  = bookingService.createPaymentOrder(userId, b.getId());
        var second = bookingService.createPaymentOrder(userId, b.getId());

        assertThat(first.getOrderId()).startsWith("order_mock_");
        assertThat(second.getOrderId()).isEqualTo(first.getOrderId());
        assertThat(first.getAmount()).isEqualTo(10000L);   // ₹100.00 → 10000 paise
        assertThat(first.getProvider()).isEqualTo("mock");
    }

    @Test
    void createPaymentOrder_otherUsersBooking_notFound() {
        Booking b = pendingBooking(Instant.now().plus(5, ChronoUnit.MINUTES), null);
        when(bookingRepository.findByIdForUpdate(b.getId())).thenReturn(Optional.of(b));

        assertThatThrownBy(() -> bookingService.createPaymentOrder(UUID.randomUUID(), b.getId()))
            .isInstanceOf(BookingException.class)
            .extracting("status").isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ── Confirm ──────────────────────────────────────────────────

    @Test
    void confirmPayment_validSignature_confirms() {
        Booking b = pendingBooking(Instant.now().plus(5, ChronoUnit.MINUTES), "order_mock_1");
        when(bookingRepository.findByIdForUpdate(b.getId())).thenReturn(Optional.of(b));
        var req = signedPayment(b);

        var response = bookingService.confirmPayment(userId, req);

        assertThat(response.getStatus()).isEqualTo("CONFIRMED");
        assertThat(response.getPaymentRef()).isEqualTo(req.getPaymentId());
        assertThat(seat.getStatus()).isEqualTo(Seat.SeatStatus.BOOKED);
    }

    @Test
    void confirmPayment_sameRequestTwice_isIdempotent() {
        Booking b = pendingBooking(Instant.now().plus(5, ChronoUnit.MINUTES), "order_mock_1");
        when(bookingRepository.findByIdForUpdate(b.getId())).thenReturn(Optional.of(b));
        var req = signedPayment(b);

        bookingService.confirmPayment(userId, req);
        var again = bookingService.confirmPayment(userId, req);

        assertThat(again.getStatus()).isEqualTo("CONFIRMED");
        verify(seatRepository, times(1)).saveAll(any());   // seats written only once
    }

    @Test
    void confirmPayment_tamperedSignature_failsAndReleasesSeats() {
        Booking b = pendingBooking(Instant.now().plus(5, ChronoUnit.MINUTES), "order_mock_1");
        when(bookingRepository.findByIdForUpdate(b.getId())).thenReturn(Optional.of(b));
        when(eventRepository.findByIdForUpdate(eventId)).thenReturn(Optional.of(event));
        var req = signedPayment(b);
        req.setSignature("0".repeat(64));

        assertThatThrownBy(() -> bookingService.confirmPayment(userId, req))
            .isInstanceOf(BookingException.class)
            .extracting("status").isEqualTo(HttpStatus.PAYMENT_REQUIRED);

        assertThat(b.getStatus()).isEqualTo(Booking.BookingStatus.FAILED);
        assertThat(seat.getStatus()).isEqualTo(Seat.SeatStatus.AVAILABLE);  // no longer stuck
        assertThat(event.getAvailableSeats()).isEqualTo(11);
    }

    @Test
    void confirmPayment_wrongOrderId_rejected() {
        Booking b = pendingBooking(Instant.now().plus(5, ChronoUnit.MINUTES), "order_mock_1");
        when(bookingRepository.findByIdForUpdate(b.getId())).thenReturn(Optional.of(b));
        var req = signedPayment(b);
        req.setOrderId("order_someone_else");

        assertThatThrownBy(() -> bookingService.confirmPayment(userId, req))
            .isInstanceOf(BookingException.class)
            .extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(b.getStatus()).isEqualTo(Booking.BookingStatus.PENDING);
    }

    @Test
    void confirmPayment_afterHoldExpired_cancelsAndReleases() {
        Booking b = pendingBooking(Instant.now().minus(1, ChronoUnit.MINUTES), "order_mock_1");
        when(bookingRepository.findByIdForUpdate(b.getId())).thenReturn(Optional.of(b));
        when(eventRepository.findByIdForUpdate(eventId)).thenReturn(Optional.of(event));
        var req = signedPayment(b);

        assertThatThrownBy(() -> bookingService.confirmPayment(userId, req))
            .isInstanceOf(BookingException.class)
            .hasMessageContaining("Payment window expired");

        assertThat(b.getStatus()).isEqualTo(Booking.BookingStatus.CANCELLED);
        assertThat(seat.getStatus()).isEqualTo(Seat.SeatStatus.AVAILABLE);
        assertThat(event.getAvailableSeats()).isEqualTo(11);
    }

    // ── Cancel / expire ──────────────────────────────────────────

    @Test
    void cancelBooking_success() {
        Booking b = pendingBooking(Instant.now().plus(5, ChronoUnit.MINUTES), null);
        when(bookingRepository.findByIdForUpdate(b.getId())).thenReturn(Optional.of(b));
        when(eventRepository.findByIdForUpdate(eventId)).thenReturn(Optional.of(event));

        var response = bookingService.cancelBooking(userId, b.getId());

        assertThat(response.getStatus()).isEqualTo("CANCELLED");
        assertThat(seat.getStatus()).isEqualTo(Seat.SeatStatus.AVAILABLE);
        assertThat(event.getAvailableSeats()).isEqualTo(11);
    }

    @Test
    void expireReservation_skipsBookingThatWasPaidMeanwhile() {
        Booking b = pendingBooking(Instant.now().minus(1, ChronoUnit.MINUTES), "order_mock_1");
        b.setStatus(Booking.BookingStatus.CONFIRMED);
        when(bookingRepository.findByIdForUpdate(b.getId())).thenReturn(Optional.of(b));

        assertThat(bookingService.expireReservation(b.getId())).isFalse();
        verifyNoInteractions(eventRepository);
    }
}
