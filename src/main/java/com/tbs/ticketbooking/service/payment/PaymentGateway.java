package com.tbs.ticketbooking.service.payment;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Abstraction over the payment provider.
 *
 * Flow (same for every provider):
 *  1. Server creates an order for the booking amount  → {@link #createOrder}
 *  2. Client completes checkout and receives (orderId, paymentId, signature)
 *  3. Server verifies the signature before confirming → {@link #verifyPaymentSignature}
 *  4. Provider also calls the webhook (safety net if the client never returns)
 *     → {@link #verifyWebhookSignature}
 *
 * The amount is ALWAYS decided server-side when the order is created, so the
 * client can never change what it pays.
 */
public interface PaymentGateway {

    /** "razorpay" or "mock" — tells the frontend which checkout to open. */
    String provider();

    /** Public key the browser checkout needs (null for mock). */
    String publicKeyId();

    GatewayOrder createOrder(UUID bookingId, BigDecimal amount, String currency);

    boolean verifyPaymentSignature(String orderId, String paymentId, String signature);

    boolean verifyWebhookSignature(String rawBody, String signature);

    /** @param amountMinor amount in the smallest currency unit (paise for INR) */
    record GatewayOrder(String orderId, long amountMinor, String currency) {}

    static long toMinorUnits(BigDecimal amount) {
        return amount.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
    }
}
