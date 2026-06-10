package com.tbs.ticketbooking.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public class BookingException extends RuntimeException {
    private final HttpStatus status;

    public BookingException(String message, HttpStatus status) {
        super(message);
        this.status = status;
    }

    public static BookingException seatUnavailable(String detail) {
        return new BookingException("Seat unavailable: " + detail, HttpStatus.CONFLICT);
    }

    public static BookingException notFound(String entity, Object id) {
        return new BookingException(entity + " not found: " + id, HttpStatus.NOT_FOUND);
    }

    public static BookingException paymentTimeout() {
        return new BookingException("Payment window expired. Booking cancelled.", HttpStatus.GONE);
    }

    public static BookingException lockAcquisitionFailed() {
        return new BookingException(
            "System is busy processing another reservation for these seats. Please retry.",
            HttpStatus.TOO_MANY_REQUESTS);
    }
}
