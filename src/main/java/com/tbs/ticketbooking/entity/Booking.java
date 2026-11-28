package com.tbs.ticketbooking.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "bookings")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "event_id", nullable = false)
    private Event event;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private BookingStatus status = BookingStatus.PENDING;

    @Column(name = "total_amount", nullable = false, precision = 10, scale = 2)
    private BigDecimal totalAmount;

    /** Gateway payment id (e.g. Razorpay pay_xxx) once payment is verified. */
    @Column(name = "payment_ref", length = 100)
    private String paymentRef;

    /** Gateway order id (e.g. Razorpay order_xxx) created server-side for this booking. */
    @Column(name = "payment_order_id", length = 100, unique = true)
    private String paymentOrderId;

    /**
     * Optimistic lock on the booking itself — together with the row lock taken
     * in BookingRepository.findByIdForUpdate this guarantees a booking can only
     * change state once (no double confirm, no confirm-after-expiry).
     */
    @Version
    private Long version;

    /** Seat hold expires – scheduler releases these seats back to AVAILABLE */
    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
        name = "booking_seats",
        joinColumns = @JoinColumn(name = "booking_id"),
        inverseJoinColumns = @JoinColumn(name = "seat_id")
    )
    @Builder.Default
    private List<Seat> seats = new ArrayList<>();

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private Instant updatedAt;

    public enum BookingStatus {
        PENDING,    // Seats held, awaiting payment
        CONFIRMED,  // Payment successful
        CANCELLED,  // Cancelled by user or system (TTL expired)
        FAILED      // Payment failed
    }
}
