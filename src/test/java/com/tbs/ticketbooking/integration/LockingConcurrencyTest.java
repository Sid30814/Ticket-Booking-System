package com.tbs.ticketbooking.integration;

import com.tbs.ticketbooking.dto.BookingDto;
import com.tbs.ticketbooking.entity.*;
import com.tbs.ticketbooking.exception.BookingException;
import com.tbs.ticketbooking.repository.*;
import com.tbs.ticketbooking.service.BookingService;
import com.tbs.ticketbooking.service.impl.BookingServiceImpl;
import com.tbs.ticketbooking.service.payment.MockPaymentGateway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Proves each locking layer works ON ITS OWN, then hammers the real
 * race conditions of a booking system (double pay, pay-vs-expiry, webhook-vs-callback).
 *
 * Every test builds its own event + seats, so tests are independent.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class LockingConcurrencyTest {

    @Autowired BookingService     bookingService;
    @Autowired BookingServiceImpl bookingServiceImpl;   // to bypass L1 (Redis) on purpose
    @Autowired MockPaymentGateway mockGateway;
    @Autowired RedissonClient     redissonClient;
    @Autowired EventRepository    eventRepository;
    @Autowired SeatRepository     seatRepository;
    @Autowired UserRepository     userRepository;
    @Autowired BookingRepository  bookingRepository;
    @Autowired PlatformTransactionManager txManager;

    // ═════════════════════════════════════════════════════════════
    // LAYER-BY-LAYER
    // ═════════════════════════════════════════════════════════════

    @Test
    @DisplayName("All layers: 50 users click the same seat at the same instant → exactly 1 wins")
    void fiftyUsersSameSeat_exactlyOneWins() throws Exception {
        Fixture f = fixture(10, 50);
        UUID seat = f.seatIds.get(0);

        List<Outcome> results = race(50, i -> () -> bookingService.reserveSeats(f.userIds.get(i), req(f, seat)));

        assertThat(successes(results)).isEqualTo(1);
        // every loser got a clean business error, nothing unexpected
        results.stream().filter(o -> o.error != null).forEach(o ->
            assertThat(o.error).isInstanceOf(BookingException.class));
        assertThat(seatStatus(seat)).isEqualTo(Seat.SeatStatus.RESERVED);
        assertThat(availableSeats(f)).isEqualTo(9);
        assertInvariants(f);
    }

    @Test
    @DisplayName("All layers: 40 users grab overlapping seat sets → no seat sold twice, counter exact")
    void overlappingSeatSets_noSeatSoldTwice() throws Exception {
        Fixture f = fixture(12, 40);
        Random rnd = new Random(42);
        List<List<UUID>> requests = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            List<UUID> pick = new ArrayList<>(f.seatIds);
            Collections.shuffle(pick, rnd);              // random ORDER too → deadlock bait
            requests.add(pick.subList(0, 2 + rnd.nextInt(2)));
        }

        List<Outcome> results = race(40, i -> () -> {
            var r = new BookingDto.ReservationRequest();
            r.setEventId(f.eventId);
            r.setSeatIds(requests.get(i));
            return bookingService.reserveSeats(f.userIds.get(i), r);
        });

        assertThat(successes(results)).isGreaterThanOrEqualTo(4);   // 12 seats / ≤3 per request
        assertInvariants(f);
    }

    @Test
    @DisplayName("L2 alone (Redis lock bypassed): 20 threads same seat → still exactly 1 wins")
    void dbRowLocksAlone_preventDoubleBooking() throws Exception {
        Fixture f = fixture(5, 20);
        UUID seat = f.seatIds.get(0);

        List<Outcome> results = race(20, i -> () -> bookingServiceImpl.doReserveSeats(f.userIds.get(i), req(f, seat)));

        assertThat(successes(results)).isEqualTo(1);
        assertThat(availableSeats(f)).isEqualTo(4);
        assertInvariants(f);
    }

    @Test
    @DisplayName("L2 alone: 20 threads book 20 DIFFERENT seats → all win, counter has no lost updates")
    void dbEventLock_preventsLostCounterUpdates() throws Exception {
        Fixture f = fixture(20, 20);

        List<Outcome> results = race(20, i ->
            () -> bookingServiceImpl.doReserveSeats(f.userIds.get(i), req(f, f.seatIds.get(i))));

        assertThat(successes(results)).isEqualTo(20);
        assertThat(availableSeats(f)).isZero();        // 20 - 20, not "20 - whoever won the race"
        assertThat(eventRepository.findById(f.eventId).orElseThrow().getStatus())
            .isEqualTo(Event.EventStatus.SOLD_OUT);
        assertInvariants(f);
    }

    @Test
    @DisplayName("L3 alone: stale Seat write (old @Version) is rejected")
    void optimisticVersion_rejectsStaleWrite() {
        Fixture f = fixture(1, 0);
        Seat copyA = seatRepository.findById(f.seatIds.get(0)).orElseThrow();
        Seat copyB = seatRepository.findById(f.seatIds.get(0)).orElseThrow();   // same version

        copyA.setStatus(Seat.SeatStatus.RESERVED);
        seatRepository.save(copyA);                                             // version 0 → 1

        copyB.setStatus(Seat.SeatStatus.BOOKED);
        assertThatThrownBy(() -> seatRepository.save(copyB))                    // still thinks version 0
            .isInstanceOf(ObjectOptimisticLockingFailureException.class);
        assertThat(seatStatus(f.seatIds.get(0))).isEqualTo(Seat.SeatStatus.RESERVED);
    }

    @Test
    @DisplayName("L3 alone: stale Booking write (old @Version) is rejected")
    void optimisticVersion_onBooking() {
        Fixture f = fixture(1, 1);
        var b = bookingService.reserveSeats(f.userIds.get(0), req(f, f.seatIds.get(0)));
        Booking copyA = bookingRepository.findById(b.getId()).orElseThrow();
        Booking copyB = bookingRepository.findById(b.getId()).orElseThrow();

        copyA.setStatus(Booking.BookingStatus.CANCELLED);
        bookingRepository.save(copyA);
        copyB.setStatus(Booking.BookingStatus.CONFIRMED);
        assertThatThrownBy(() -> bookingRepository.save(copyB))
            .isInstanceOf(ObjectOptimisticLockingFailureException.class);
    }

    @Test
    @DisplayName("L1 alone: while another node holds the event lock, a request fails fast with 429")
    void redisLockHeld_requestGets429() throws Exception {
        Fixture f = fixture(2, 1);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        Thread otherNode = new Thread(() -> {
            RLock lock = redissonClient.getLock("seat_lock:event:" + f.eventId);
            try {
                lock.tryLock(1, 30, TimeUnit.SECONDS);
                held.countDown();
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            } finally {
                lock.unlock();
            }
        });
        otherNode.start();
        held.await();

        long t0 = System.nanoTime();
        try {
            assertThatThrownBy(() -> bookingService.reserveSeats(f.userIds.get(0), req(f, f.seatIds.get(0))))
                .isInstanceOf(BookingException.class)
                .extracting("status").isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            assertThat(waitedMs).isBetween(4_500L, 8_000L);   // waited the 5s budget, then gave up
        } finally {
            release.countDown();
            otherNode.join();
        }
        assertThat(seatStatus(f.seatIds.get(0))).isEqualTo(Seat.SeatStatus.AVAILABLE);
        // and once released, the same request goes through
        assertThat(bookingService.reserveSeats(f.userIds.get(0), req(f, f.seatIds.get(0))).getStatus())
            .isEqualTo("PENDING");
    }

    // ═════════════════════════════════════════════════════════════
    // PAYMENT RACES (booking row lock + @Version on Booking)
    // ═════════════════════════════════════════════════════════════

    @Test
    @DisplayName("Double-click Pay: 10 concurrent identical confirmations → booking confirmed exactly once")
    void doublePay_sameSignedPayment_confirmedOnce() throws Exception {
        Fixture f = fixture(3, 1);
        UUID user = f.userIds.get(0);
        var booking = bookingService.reserveSeats(user, req(f, f.seatIds.get(0)));
        var payReq  = signed(user, booking.getId());
        long versionBefore = version(booking.getId());

        List<Outcome> results = race(10, i -> () -> bookingService.confirmPayment(user, payReq));

        assertThat(successes(results)).isEqualTo(10);       // all see CONFIRMED (idempotent)
        assertThat(version(booking.getId())).isEqualTo(versionBefore + 1);   // but only ONE write
        assertThat(seatStatus(f.seatIds.get(0))).isEqualTo(Seat.SeatStatus.BOOKED);
        assertInvariants(f);
    }

    @Test
    @DisplayName("Two different payments for one booking → exactly one accepted, other flagged for refund")
    void twoDifferentPayments_onlyOneAccepted() throws Exception {
        Fixture f = fixture(3, 1);
        UUID user = f.userIds.get(0);
        var booking = bookingService.reserveSeats(user, req(f, f.seatIds.get(0)));
        var payA = signed(user, booking.getId());
        var payB = signed(user, booking.getId());   // same order, second payment id

        List<Outcome> results = race(10, i -> () -> bookingService.confirmPayment(user, i % 2 == 0 ? payA : payB));

        String winner = bookingRepository.findById(booking.getId()).orElseThrow().getPaymentRef();
        assertThat(winner).isIn(payA.getPaymentId(), payB.getPaymentId());
        assertThat(successes(results)).isEqualTo(5);         // every call with the winning id
        results.stream().filter(o -> o.error != null).forEach(o ->
            assertThat(o.error).isInstanceOf(BookingException.class)
                .extracting("status").isEqualTo(HttpStatus.CONFLICT));
        assertInvariants(f);
    }

    @Test
    @DisplayName("Webhook and browser callback arrive together → confirmed once")
    void webhookVsCallback_confirmedOnce() throws Exception {
        for (int round = 0; round < 10; round++) {
            Fixture f = fixture(2, 1);
            UUID user = f.userIds.get(0);
            var booking = bookingService.reserveSeats(user, req(f, f.seatIds.get(0)));
            var payReq  = signed(user, booking.getId());
            long versionBefore = version(booking.getId());

            race(2, i -> () -> {
                if (i == 0) return bookingService.confirmPayment(user, payReq);
                bookingService.confirmPaymentFromWebhook(payReq.getOrderId(), payReq.getPaymentId());
                return null;
            }).forEach(o -> assertThat(o.error).isNull());

            assertThat(version(booking.getId())).isEqualTo(versionBefore + 1);
            assertThat(seatStatus(f.seatIds.get(0))).isEqualTo(Seat.SeatStatus.BOOKED);
            assertInvariants(f);
        }
    }

    @Test
    @DisplayName("Late payment vs expiry scheduler vs user cancel → seats released exactly once")
    void payVsExpiryVsCancel_seatsReleasedOnce() throws Exception {
        for (int round = 0; round < 10; round++) {
            Fixture f = fixture(4, 1);
            UUID user = f.userIds.get(0);
            var booking = bookingService.reserveSeats(user, req(f, f.seatIds.get(0), f.seatIds.get(1)));
            var payReq  = signed(user, booking.getId());
            forceExpire(booking.getId());

            race(3, i -> () -> switch (i) {
                case 0  -> bookingService.confirmPayment(user, payReq);
                case 1  -> bookingService.expireReservation(booking.getId());
                default -> bookingService.cancelBooking(user, booking.getId());
            });

            assertThat(bookingRepository.findById(booking.getId()).orElseThrow().getStatus())
                .isEqualTo(Booking.BookingStatus.CANCELLED);
            assertThat(availableSeats(f)).isEqualTo(4);   // +2 exactly once, not +4 or +6
            assertInvariants(f);
        }
    }

    @Test
    @DisplayName("In-time payment vs user cancel → either fully paid or fully cancelled, never half")
    void payVsCancel_neverHalfState() throws Exception {
        for (int round = 0; round < 10; round++) {
            Fixture f = fixture(3, 1);
            UUID user = f.userIds.get(0);
            var booking = bookingService.reserveSeats(user, req(f, f.seatIds.get(0)));
            var payReq  = signed(user, booking.getId());

            race(2, i -> () -> i == 0
                ? bookingService.confirmPayment(user, payReq)
                : bookingService.cancelBooking(user, booking.getId()));

            var status = bookingRepository.findById(booking.getId()).orElseThrow().getStatus();
            if (status == Booking.BookingStatus.CONFIRMED) {
                assertThat(seatStatus(f.seatIds.get(0))).isEqualTo(Seat.SeatStatus.BOOKED);
                assertThat(availableSeats(f)).isEqualTo(2);
            } else {
                assertThat(status).isEqualTo(Booking.BookingStatus.CANCELLED);
                assertThat(seatStatus(f.seatIds.get(0))).isEqualTo(Seat.SeatStatus.AVAILABLE);
                assertThat(availableSeats(f)).isEqualTo(3);
            }
            assertInvariants(f);
        }
    }

    @Test
    @DisplayName("Bad signature → booking FAILED and seats released immediately (no stuck seats)")
    void badSignature_releasesSeats() {
        Fixture f = fixture(2, 1);
        UUID user = f.userIds.get(0);
        var booking = bookingService.reserveSeats(user, req(f, f.seatIds.get(0)));
        var payReq  = signed(user, booking.getId());
        payReq.setSignature("deadbeef".repeat(8));

        assertThatThrownBy(() -> bookingService.confirmPayment(user, payReq))
            .isInstanceOf(BookingException.class)
            .extracting("status").isEqualTo(HttpStatus.PAYMENT_REQUIRED);

        assertThat(bookingRepository.findById(booking.getId()).orElseThrow().getStatus())
            .isEqualTo(Booking.BookingStatus.FAILED);   // persisted despite the exception
        assertThat(seatStatus(f.seatIds.get(0))).isEqualTo(Seat.SeatStatus.AVAILABLE);
        assertThat(availableSeats(f)).isEqualTo(2);
    }

    @Test
    @DisplayName("Released seat can immediately be booked by someone else")
    void releasedSeat_isRebookable() {
        Fixture f = fixture(1, 2);
        var first = bookingService.reserveSeats(f.userIds.get(0), req(f, f.seatIds.get(0)));
        forceExpire(first.getId());
        assertThat(bookingService.expireReservation(first.getId())).isTrue();
        assertThat(bookingService.expireReservation(first.getId())).isFalse();   // idempotent

        var second = bookingService.reserveSeats(f.userIds.get(1), req(f, f.seatIds.get(0)));
        assertThat(second.getStatus()).isEqualTo("PENDING");
        assertInvariants(f);
    }

    // ═════════════════════════════════════════════════════════════
    // HELPERS
    // ═════════════════════════════════════════════════════════════

    record Fixture(UUID eventId, int totalSeats, List<UUID> seatIds, List<UUID> userIds) {}
    record Outcome(Object value, Throwable error) {}

    interface TaskFactory { Callable<Object> task(int i); }

    /** Run n tasks released at the same instant; collect every result or exception. */
    private List<Outcome> race(int n, TaskFactory factory) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Callable<Object> c = factory.task(i);
            futures.add(pool.submit(() -> { start.await(); return c.call(); }));
        }
        start.countDown();
        List<Outcome> out = new ArrayList<>();
        for (Future<Object> fu : futures) {
            try {
                out.add(new Outcome(fu.get(60, TimeUnit.SECONDS), null));
            } catch (ExecutionException e) {
                out.add(new Outcome(null, e.getCause()));
            }
        }
        pool.shutdown();
        return out;
    }

    private static long successes(List<Outcome> r) {
        return r.stream().filter(o -> o.error == null).count();
    }

    private Fixture fixture(int seatCount, int userCount) {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        Event event = eventRepository.save(Event.builder()
            .name("Lock Test " + tag).venue("Hall")
            .eventDate(Instant.now().plus(7, ChronoUnit.DAYS))
            .totalSeats(seatCount).availableSeats(seatCount)
            .price(BigDecimal.valueOf(250)).status(Event.EventStatus.ACTIVE).build());

        List<Seat> seats = new ArrayList<>();
        for (int i = 1; i <= seatCount; i++) {
            seats.add(Seat.builder().event(event).seatNumber("S" + i).section("Main")
                .seatType(Seat.SeatType.STANDARD).status(Seat.SeatStatus.AVAILABLE).build());
        }
        List<UUID> seatIds = seatRepository.saveAll(seats).stream().map(Seat::getId).toList();

        List<User> users = new ArrayList<>();
        for (int i = 0; i < userCount; i++) {
            users.add(User.builder().username("lk_" + tag + "_" + i).email("lk_" + tag + "_" + i + "@t.io")
                .password("x").role(User.Role.USER).build());
        }
        List<UUID> userIds = userRepository.saveAll(users).stream().map(User::getId).toList();
        return new Fixture(event.getId(), seatCount, seatIds, userIds);
    }

    private static BookingDto.ReservationRequest req(Fixture f, UUID... seats) {
        var r = new BookingDto.ReservationRequest();
        r.setEventId(f.eventId);
        r.setSeatIds(List.of(seats));
        return r;
    }

    private BookingDto.PaymentRequest signed(UUID user, UUID bookingId) {
        var order = bookingService.createPaymentOrder(user, bookingId);
        var paid  = mockGateway.simulateSuccessfulPayment(order.getOrderId());
        var r = new BookingDto.PaymentRequest();
        r.setBookingId(bookingId);
        r.setOrderId(paid.razorpay_order_id());
        r.setPaymentId(paid.razorpay_payment_id());
        r.setSignature(paid.razorpay_signature());
        return r;
    }

    private void forceExpire(UUID bookingId) {
        tx(() -> {
            Booking b = bookingRepository.findById(bookingId).orElseThrow();
            b.setExpiresAt(Instant.now().minusSeconds(1));
            return bookingRepository.save(b);
        });
    }

    private Seat.SeatStatus seatStatus(UUID seatId) {
        return seatRepository.findById(seatId).orElseThrow().getStatus();
    }

    private int availableSeats(Fixture f) {
        return eventRepository.findById(f.eventId).orElseThrow().getAvailableSeats();
    }

    private long version(UUID bookingId) {
        return bookingRepository.findById(bookingId).orElseThrow().getVersion();
    }

    private <T> T tx(Supplier<T> work) {
        return new TransactionTemplate(txManager).execute(s -> work.get());
    }

    /**
     * The invariants that must hold after ANY interleaving:
     *  1. no seat belongs to more than one active (PENDING/CONFIRMED) booking
     *  2. a seat is non-AVAILABLE  ⇔  it belongs to exactly one active booking
     *  3. event.availableSeats == number of AVAILABLE seats  (counter never drifts)
     */
    private void assertInvariants(Fixture f) {
        tx(() -> {
            Map<UUID, Integer> activeOwners = new HashMap<>();
            bookingRepository.findAll().stream()
                .filter(b -> b.getEvent().getId().equals(f.eventId))
                .filter(b -> b.getStatus() == Booking.BookingStatus.PENDING
                          || b.getStatus() == Booking.BookingStatus.CONFIRMED)
                .forEach(b -> b.getSeats().forEach(s -> activeOwners.merge(s.getId(), 1, Integer::sum)));

            activeOwners.forEach((seat, n) ->
                assertThat(n).as("seat %s owned by %d active bookings", seat, n).isEqualTo(1));

            long available = 0;
            for (UUID id : f.seatIds) {
                Seat s = seatRepository.findById(id).orElseThrow();
                if (s.getStatus() == Seat.SeatStatus.AVAILABLE) {
                    available++;
                    assertThat(activeOwners).as("AVAILABLE seat %s has an active booking", s.getSeatNumber())
                        .doesNotContainKey(id);
                } else {
                    assertThat(activeOwners).as("%s seat %s has no active booking", s.getStatus(), s.getSeatNumber())
                        .containsKey(id);
                }
            }
            assertThat(eventRepository.findById(f.eventId).orElseThrow().getAvailableSeats())
                .as("event counter vs actual AVAILABLE seats").isEqualTo((int) available);
            return null;
        });
    }
}
