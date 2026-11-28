package com.tbs.ticketbooking.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class BookingDto {

    @Data
    public static class ReservationRequest {
        @NotNull private UUID eventId;

        @NotEmpty @Size(min = 1, max = 10)
        private List<UUID> seatIds;
    }

    /** Sent by the browser after checkout completes (Razorpay handler response). */
    @Data
    public static class PaymentRequest {
        @NotNull private UUID bookingId;
        @NotBlank private String orderId;     // razorpay_order_id
        @NotBlank private String paymentId;   // razorpay_payment_id
        @NotBlank private String signature;   // razorpay_signature
    }

    /** Everything the browser needs to open checkout for a booking. */
    @Data
    public static class PaymentOrderResponse {
        private UUID bookingId;
        private String provider;     // "razorpay" | "mock"
        private String keyId;        // Razorpay public key (null for mock)
        private String orderId;
        private long amount;         // minor units (paise)
        private String currency;
        private Instant expiresAt;
    }

    @Data
    public static class BookingResponse {
        private UUID id;
        private UUID eventId;
        private String eventName;
        private String status;
        private BigDecimal totalAmount;
        private Instant expiresAt;
        private Instant confirmedAt;
        private String paymentOrderId;
        private String paymentRef;
        private List<SeatInfo> seats;
    }

    @Data
    public static class SeatInfo {
        private UUID id;
        private String seatNumber;
        private String section;
        private String seatType;
        private String status;
    }
}
