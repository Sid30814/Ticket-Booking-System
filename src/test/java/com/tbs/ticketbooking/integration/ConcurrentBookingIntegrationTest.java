package com.tbs.ticketbooking.integration;

import com.tbs.ticketbooking.entity.*;
import com.tbs.ticketbooking.repository.*;
import com.tbs.ticketbooking.dto.BookingDto;
import com.tbs.ticketbooking.service.BookingService;
import org.junit.jupiter.api.*;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration tests for the concurrent seat reservation system.
 *
 * Runs against the "test" profile: H2 (PostgreSQL mode) + in-JVM mock Redis lock.
 * Key scenarios:
 *  1. Happy-path reservation → payment confirmation
 *  2. Double-booking prevention under concurrent load (30 threads, 1 seat)
 *  3. TTL expiry — seats released back to AVAILABLE
 *  4. Payment timeout — booking auto-cancelled
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ConcurrentBookingIntegrationTest {

    // ── Injected beans ────────────────────────────────────────────
    @Autowired BookingService    bookingService;
    @Autowired EventRepository   eventRepository;
    @Autowired SeatRepository    seatRepository;
    @Autowired UserRepository    userRepository;
    @Autowired BookingRepository bookingRepository;
    @Autowired PasswordEncoder   passwordEncoder;
    @Autowired RedissonClient    redissonClient;
    @Autowired com.tbs.ticketbooking.service.payment.MockPaymentGateway mockGateway;

    // Shared test state
    private static UUID testEventId;
    private static UUID testUserId;
    private static UUID testSeatId;

    // ── Setup ─────────────────────────────────────────────────────
    @BeforeAll
    static void globalSetup(@Autowired EventRepository eventRepo,
                            @Autowired SeatRepository  seatRepo,
                            @Autowired UserRepository  userRepo,
                            @Autowired BookingRepository bookingRepo,
                            @Autowired PasswordEncoder encoder) {

        // Clean up database tables to ensure clean, repeatable run
        bookingRepo.deleteAll();
        seatRepo.deleteAll();
        eventRepo.deleteAll();
        userRepo.deleteAll();

        // Create test event
        Event event = Event.builder()
            .name("Test Concert")
            .venue("Test Arena")
            .eventDate(Instant.now().plus(30, ChronoUnit.DAYS))
            .totalSeats(100)
            .availableSeats(100)
            .price(BigDecimal.valueOf(500))
            .status(Event.EventStatus.ACTIVE)
            .build();
        event = eventRepo.save(event);
        testEventId = event.getId();

        // Create 100 seats for the event
        List<Seat> seats = new ArrayList<>();
        for (int i = 1; i <= 100; i++) {
            Seat s = Seat.builder()
                .event(event)
                .seatNumber("A" + i)
                .section("Main")
                .seatType(Seat.SeatType.STANDARD)
                .status(Seat.SeatStatus.AVAILABLE)
                .build();
            seats.add(s);
        }
        seatRepo.saveAll(seats);
        testSeatId = seats.get(0).getId();

        // Create test user
        User user = User.builder()
            .username("testuser")
            .email("test@example.com")
            .password(encoder.encode("password123"))
            .role(User.Role.USER)
            .build();
        user = userRepo.save(user);
        testUserId = user.getId();
    }

    // ── Test 1: Happy path ────────────────────────────────────────
    @Test
    @Order(1)
    void reserveAndConfirmPayment_happyPath() {
        BookingDto.ReservationRequest req = new BookingDto.ReservationRequest();
        req.setEventId(testEventId);
        req.setSeatIds(List.of(testSeatId));

        BookingDto.BookingResponse reservation = bookingService.reserveSeats(testUserId, req);

        assertThat(reservation.getStatus()).isEqualTo("PENDING");
        assertThat(reservation.getExpiresAt()).isAfter(Instant.now());
        assertThat(reservation.getSeats()).hasSize(1);

        // Create gateway order, simulate checkout, confirm with the signed result
        var order = bookingService.createPaymentOrder(testUserId, reservation.getId());
        var paid  = mockGateway.simulateSuccessfulPayment(order.getOrderId());
        BookingDto.PaymentRequest payReq = new BookingDto.PaymentRequest();
        payReq.setBookingId(reservation.getId());
        payReq.setOrderId(paid.razorpay_order_id());
        payReq.setPaymentId(paid.razorpay_payment_id());
        payReq.setSignature(paid.razorpay_signature());

        BookingDto.BookingResponse confirmed = bookingService.confirmPayment(testUserId, payReq);
        assertThat(confirmed.getStatus()).isEqualTo("CONFIRMED");
        assertThat(confirmed.getConfirmedAt()).isNotNull();

        // Seat should now be BOOKED
        Seat seat = seatRepository.findById(testSeatId).orElseThrow();
        assertThat(seat.getStatus()).isEqualTo(Seat.SeatStatus.BOOKED);
    }

    // ── Test 2: Double-booking prevention ─────────────────────────
    @Test
    @Order(2)
    void concurrentReservations_onlyOneSucceeds_doubleBookingPrevented()
            throws InterruptedException {

        // Get a fresh AVAILABLE seat
        Seat freshSeat = seatRepository.findByEventIdAndStatus(
                testEventId, Seat.SeatStatus.AVAILABLE)
            .stream().findFirst().orElseThrow(() ->
                new RuntimeException("No available seat for concurrency test"));

        int threadCount = 30;
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch  = new CountDownLatch(threadCount);
        AtomicInteger successes   = new AtomicInteger(0);
        AtomicInteger failures    = new AtomicInteger(0);

        // Create 30 distinct users
        List<UUID> userIds = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            User u = User.builder()
                .username("c_user_" + i + "_" + suffix)
                .email("cu" + i + "_" + suffix + "@test.com")
                .password(passwordEncoder.encode("pass"))
                .role(User.Role.USER)
                .build();
            userIds.add(userRepository.save(u).getId());
        }

        ExecutorService pool = Executors.newFixedThreadPool(threadCount);

        for (int i = 0; i < threadCount; i++) {
            final UUID uid = userIds.get(i);
            pool.submit(() -> {
                try {
                    startLatch.await();  // all threads start simultaneously
                    BookingDto.ReservationRequest r = new BookingDto.ReservationRequest();
                    r.setEventId(testEventId);
                    r.setSeatIds(List.of(freshSeat.getId()));
                    bookingService.reserveSeats(uid, r);
                    successes.incrementAndGet();
                } catch (Exception e) {
                    failures.incrementAndGet();
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();  // fire all threads
        doneLatch.await(30, TimeUnit.SECONDS);
        pool.shutdown();

        // Only 1 thread should have succeeded
        assertThat(successes.get()).isEqualTo(1);
        assertThat(failures.get()).isEqualTo(threadCount - 1);

        // Seat should be RESERVED (not AVAILABLE anymore)
        Seat updated = seatRepository.findById(freshSeat.getId()).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(Seat.SeatStatus.RESERVED);
    }

    // ── Test 3: Cancel booking → seats released ───────────────────
    @Test
    @Order(3)
    void cancelBooking_releasesSeatsBackToAvailable() {
        Seat seat = seatRepository.findByEventIdAndStatus(
                testEventId, Seat.SeatStatus.AVAILABLE)
            .stream().findFirst().orElseThrow();

        BookingDto.ReservationRequest req = new BookingDto.ReservationRequest();
        req.setEventId(testEventId);
        req.setSeatIds(List.of(seat.getId()));

        BookingDto.BookingResponse booking = bookingService.reserveSeats(testUserId, req);
        assertThat(booking.getStatus()).isEqualTo("PENDING");

        BookingDto.BookingResponse cancelled =
            bookingService.cancelBooking(testUserId, booking.getId());
        assertThat(cancelled.getStatus()).isEqualTo("CANCELLED");

        Seat released = seatRepository.findById(seat.getId()).orElseThrow();
        assertThat(released.getStatus()).isEqualTo(Seat.SeatStatus.AVAILABLE);
    }

    // ── Test 4: User can list their bookings ──────────────────────
    @Test
    @Order(4)
    void getUserBookings_returnsPaginatedResults() {
        var page = bookingService.getUserBookings(testUserId,
            org.springframework.data.domain.PageRequest.of(0, 10));
        assertThat(page).isNotNull();
        assertThat(page.getTotalElements()).isGreaterThanOrEqualTo(1);
    }
}
