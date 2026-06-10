package com.tbs.ticketbooking.service;

import com.tbs.ticketbooking.dto.BookingDto;
import com.tbs.ticketbooking.entity.*;
import com.tbs.ticketbooking.exception.BookingException;
import com.tbs.ticketbooking.repository.*;
import com.tbs.ticketbooking.service.impl.BookingServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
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

    @InjectMocks
    private BookingServiceImpl bookingService;

    private UUID userId;
    private UUID eventId;
    private UUID seatId;
    private User user;
    private Event event;
    private Seat seat;

    @BeforeEach
    void setUp() throws InterruptedException {
        userId = UUID.randomUUID();
        eventId = UUID.randomUUID();
        seatId = UUID.randomUUID();

        user = User.builder()
                .id(userId)
                .username("john_doe")
                .email("john@example.com")
                .role(User.Role.USER)
                .build();

        event = Event.builder()
                .id(eventId)
                .name("Rock Concert")
                .venue("Arena")
                .price(BigDecimal.valueOf(100.00))
                .status(Event.EventStatus.ACTIVE)
                .availableSeats(10)
                .totalSeats(10)
                .build();

        seat = Seat.builder()
                .id(seatId)
                .event(event)
                .seatNumber("A1")
                .section("Front")
                .seatType(Seat.SeatType.STANDARD)
                .status(Seat.SeatStatus.AVAILABLE)
                .build();

        // Inject configuration values manually
        ReflectionTestUtils.setField(bookingService, "reservationTtlMinutes", 10);
        ReflectionTestUtils.setField(bookingService, "paymentTimeoutMinutes", 10);
        // Wire the self-reference that @Lazy @Autowired would normally provide
        ReflectionTestUtils.setField(bookingService, "self", bookingService);
    }

    @Test
    void reserveSeats_success() throws InterruptedException {
        // Arrange
        BookingDto.ReservationRequest request = new BookingDto.ReservationRequest();
        request.setEventId(eventId);
        request.setSeatIds(List.of(seatId));

        when(redissonClient.getLock(anyString())).thenReturn(rLock);
        when(rLock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(eventRepository.findById(eventId)).thenReturn(Optional.of(event));
        when(seatRepository.findByIdsWithLock(List.of(seatId))).thenReturn(List.of(seat));
        
        Booking expectedBooking = Booking.builder()
                .id(UUID.randomUUID())
                .user(user)
                .event(event)
                .status(Booking.BookingStatus.PENDING)
                .totalAmount(BigDecimal.valueOf(100.00))
                .seats(List.of(seat))
                .expiresAt(Instant.now().plus(10, ChronoUnit.MINUTES))
                .build();
        when(bookingRepository.save(any(Booking.class))).thenReturn(expectedBooking);

        // Act
        BookingDto.BookingResponse response = bookingService.reserveSeats(userId, request);

        // Assert
        assertThat(response).isNotNull();
        assertThat(response.getStatus()).isEqualTo("PENDING");
        assertThat(response.getTotalAmount()).isEqualByComparingTo(BigDecimal.valueOf(100.00));
        assertThat(response.getSeats()).hasSize(1);
        assertThat(response.getSeats().get(0).getSeatNumber()).isEqualTo("A1");

        // Verify status updates
        assertThat(seat.getStatus()).isEqualTo(Seat.SeatStatus.RESERVED);
        assertThat(event.getAvailableSeats()).isEqualTo(9);

        verify(seatRepository).saveAll(anyList());
        verify(eventRepository).save(event);
        verify(bookingRepository).save(any(Booking.class));
        verify(rLock).unlock();
    }

    @Test
    void reserveSeats_lockAcquisitionFailed() throws InterruptedException {
        // Arrange
        BookingDto.ReservationRequest request = new BookingDto.ReservationRequest();
        request.setEventId(eventId);
        request.setSeatIds(List.of(seatId));

        when(redissonClient.getLock(anyString())).thenReturn(rLock);
        when(rLock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(false);

        // Act & Assert
        assertThatThrownBy(() -> bookingService.reserveSeats(userId, request))
                .isInstanceOf(BookingException.class)
                .hasMessageContaining("System is busy processing another reservation");
    }

    @Test
    void confirmPayment_success() {
        // Arrange
        UUID bookingId = UUID.randomUUID();
        BookingDto.PaymentRequest request = new BookingDto.PaymentRequest();
        request.setBookingId(bookingId);
        request.setPaymentRef("PAY-12345");

        Booking booking = Booking.builder()
                .id(bookingId)
                .user(user)
                .event(event)
                .status(Booking.BookingStatus.PENDING)
                .totalAmount(BigDecimal.valueOf(100.00))
                .seats(List.of(seat))
                .expiresAt(Instant.now().plus(10, ChronoUnit.MINUTES))
                .build();

        when(bookingRepository.findByIdAndUserId(bookingId, userId)).thenReturn(Optional.of(booking));
        when(bookingRepository.save(any(Booking.class))).thenAnswer(invocation -> invocation.getArgument(0));

        // Act
        BookingDto.BookingResponse response = bookingService.confirmPayment(userId, request);

        // Assert
        assertThat(response).isNotNull();
        assertThat(response.getStatus()).isEqualTo("CONFIRMED");
        assertThat(seat.getStatus()).isEqualTo(Seat.SeatStatus.BOOKED);
        verify(seatRepository).saveAll(List.of(seat));
    }

    @Test
    void confirmPayment_timeoutExpired() {
        // Arrange
        UUID bookingId = UUID.randomUUID();
        BookingDto.PaymentRequest request = new BookingDto.PaymentRequest();
        request.setBookingId(bookingId);
        request.setPaymentRef("PAY-12345");

        seat.setStatus(Seat.SeatStatus.RESERVED);

        Booking booking = Booking.builder()
                .id(bookingId)
                .user(user)
                .event(event)
                .status(Booking.BookingStatus.PENDING)
                .totalAmount(BigDecimal.valueOf(100.00))
                .seats(List.of(seat))
                .expiresAt(Instant.now().minus(5, ChronoUnit.MINUTES)) // already expired
                .build();

        when(bookingRepository.findByIdAndUserId(bookingId, userId)).thenReturn(Optional.of(booking));

        // Act & Assert
        assertThatThrownBy(() -> bookingService.confirmPayment(userId, request))
                .isInstanceOf(BookingException.class)
                .hasMessageContaining("Payment window expired");

        assertThat(booking.getStatus()).isEqualTo(Booking.BookingStatus.CANCELLED);
        assertThat(seat.getStatus()).isEqualTo(Seat.SeatStatus.AVAILABLE);
        assertThat(event.getAvailableSeats()).isEqualTo(11); // incremented from 10
    }

    @Test
    void cancelBooking_success() {
        // Arrange
        UUID bookingId = UUID.randomUUID();
        seat.setStatus(Seat.SeatStatus.RESERVED);

        Booking booking = Booking.builder()
                .id(bookingId)
                .user(user)
                .event(event)
                .status(Booking.BookingStatus.PENDING)
                .totalAmount(BigDecimal.valueOf(100.00))
                .seats(List.of(seat))
                .expiresAt(Instant.now().plus(10, ChronoUnit.MINUTES))
                .build();

        when(bookingRepository.findByIdAndUserId(bookingId, userId)).thenReturn(Optional.of(booking));

        // Act
        BookingDto.BookingResponse response = bookingService.cancelBooking(userId, bookingId);

        // Assert
        assertThat(response).isNotNull();
        assertThat(response.getStatus()).isEqualTo("CANCELLED");
        assertThat(seat.getStatus()).isEqualTo(Seat.SeatStatus.AVAILABLE);
        assertThat(event.getAvailableSeats()).isEqualTo(11); // incremented
        verify(bookingRepository).save(booking);
    }
}
