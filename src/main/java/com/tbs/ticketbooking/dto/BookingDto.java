package com.tbs.ticketbooking.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class BookingDto {

    @Data
    public static class ReservationRequest {
        private UUID eventId;

        @NotEmpty @Size(min = 1, max = 10)
        private List<UUID> seatIds;
    }

    @Data
    public static class PaymentRequest {
        private UUID bookingId;
        /** Simulated payment reference from a payment gateway */
        private String paymentRef;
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
