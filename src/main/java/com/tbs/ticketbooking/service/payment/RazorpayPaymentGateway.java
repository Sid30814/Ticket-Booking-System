package com.tbs.ticketbooking.service.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tbs.ticketbooking.exception.BookingException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

/**
 * Real Razorpay integration (Orders API + signature verification).
 * Works with test-mode keys (rzp_test_…) and live keys alike.
 *
 * Enable with:  PAYMENT_PROVIDER=razorpay RAZORPAY_KEY_ID=… RAZORPAY_KEY_SECRET=…
 *               RAZORPAY_WEBHOOK_SECRET=…   (optional, for the webhook)
 */
@Component
@ConditionalOnProperty(name = "payment.provider", havingValue = "razorpay")
@Slf4j
public class RazorpayPaymentGateway implements PaymentGateway {

    private static final String ORDERS_URL = "https://api.razorpay.com/v1/orders";

    private final String keyId;
    private final String keySecret;
    private final String webhookSecret;
    private final ObjectMapper objectMapper;
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5)).build();

    public RazorpayPaymentGateway(@Value("${payment.razorpay.key-id}") String keyId,
                                  @Value("${payment.razorpay.key-secret}") String keySecret,
                                  @Value("${payment.razorpay.webhook-secret:}") String webhookSecret,
                                  ObjectMapper objectMapper) {
        if (keyId == null || keyId.isBlank() || keySecret == null || keySecret.isBlank()) {
            throw new IllegalStateException(
                "payment.provider=razorpay but RAZORPAY_KEY_ID / RAZORPAY_KEY_SECRET are not set");
        }
        this.keyId = keyId;
        this.keySecret = keySecret;
        this.webhookSecret = webhookSecret;
        this.objectMapper = objectMapper;
    }

    @Override public String provider()    { return "razorpay"; }
    @Override public String publicKeyId() { return keyId; }

    @Override
    public GatewayOrder createOrder(UUID bookingId, BigDecimal amount, String currency) {
        long amountMinor = PaymentGateway.toMinorUnits(amount);
        try {
            String body = objectMapper.writeValueAsString(Map.of(
                "amount", amountMinor,
                "currency", currency,
                "receipt", bookingId.toString(),          // 36 chars, Razorpay limit is 40
                "notes", Map.of("bookingId", bookingId.toString())));

            String auth = Base64.getEncoder().encodeToString(
                (keyId + ":" + keySecret).getBytes(StandardCharsets.UTF_8));

            HttpRequest req = HttpRequest.newBuilder(URI.create(ORDERS_URL))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Basic " + auth)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() / 100 != 2) {
                log.error("Razorpay order creation failed: status={} body={}", res.statusCode(), res.body());
                throw new BookingException("Payment gateway rejected the order", HttpStatus.BAD_GATEWAY);
            }
            JsonNode json = objectMapper.readTree(res.body());
            return new GatewayOrder(json.get("id").asText(), json.get("amount").asLong(),
                json.get("currency").asText());

        } catch (BookingException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BookingException("Payment gateway unavailable", HttpStatus.BAD_GATEWAY);
        } catch (Exception e) {
            log.error("Razorpay order creation error", e);
            throw new BookingException("Payment gateway unavailable", HttpStatus.BAD_GATEWAY);
        }
    }

    /** Razorpay: signature = HMAC_SHA256(order_id + "|" + payment_id, key_secret) */
    @Override
    public boolean verifyPaymentSignature(String orderId, String paymentId, String signature) {
        return HmacUtil.matches(keySecret, orderId + "|" + paymentId, signature);
    }

    /** Razorpay: X-Razorpay-Signature = HMAC_SHA256(raw request body, webhook_secret) */
    @Override
    public boolean verifyWebhookSignature(String rawBody, String signature) {
        return HmacUtil.matches(webhookSecret, rawBody, signature);
    }
}
