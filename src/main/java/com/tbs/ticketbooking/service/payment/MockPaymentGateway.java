package com.tbs.ticketbooking.service.payment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Local stand-in for Razorpay, used when no keys are configured.
 *
 * It follows the exact same protocol (server-created order, HMAC signature
 * over "orderId|paymentId"), so the booking code path is identical to
 * production — only the "checkout" step is simulated by
 * {@link #simulateSuccessfulPayment}.
 *
 * NEVER enable this in production: anyone logged in can sign a payment.
 */
@Component
@ConditionalOnProperty(name = "payment.provider", havingValue = "mock", matchIfMissing = true)
public class MockPaymentGateway implements PaymentGateway {

    private final String secret;

    public MockPaymentGateway(@Value("${payment.mock.secret:mock-gateway-secret}") String secret) {
        this.secret = secret;
    }

    @Override public String provider()    { return "mock"; }
    @Override public String publicKeyId() { return null; }

    @Override
    public GatewayOrder createOrder(UUID bookingId, BigDecimal amount, String currency) {
        String orderId = "order_mock_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        return new GatewayOrder(orderId, PaymentGateway.toMinorUnits(amount), currency);
    }

    @Override
    public boolean verifyPaymentSignature(String orderId, String paymentId, String signature) {
        return HmacUtil.matches(secret, orderId + "|" + paymentId, signature);
    }

    @Override
    public boolean verifyWebhookSignature(String rawBody, String signature) {
        return HmacUtil.matches(secret, rawBody, signature);
    }

    /** What Razorpay checkout would hand back to the browser after a successful payment. */
    public SimulatedPayment simulateSuccessfulPayment(String orderId) {
        String paymentId = "pay_mock_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        return new SimulatedPayment(orderId, paymentId, HmacUtil.sha256Hex(secret, orderId + "|" + paymentId));
    }

    public record SimulatedPayment(String razorpay_order_id,
                                   String razorpay_payment_id,
                                   String razorpay_signature) {}
}
