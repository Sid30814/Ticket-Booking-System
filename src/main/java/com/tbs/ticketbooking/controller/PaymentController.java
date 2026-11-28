package com.tbs.ticketbooking.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tbs.ticketbooking.exception.BookingException;
import com.tbs.ticketbooking.service.BookingService;
import com.tbs.ticketbooking.service.payment.PaymentGateway;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
@Slf4j
public class PaymentController {

    private final PaymentGateway gateway;
    private final BookingService bookingService;
    private final ObjectMapper   objectMapper;

    /**
     * POST /api/payments/webhook — called by Razorpay (configure in Dashboard → Webhooks,
     * events: payment.captured, order.paid). Confirms the booking even if the user closed
     * the browser before our /pay callback ran.
     *
     * Always answers 200 once the signature is valid so Razorpay doesn't retry
     * business rejections (expired / already confirmed) forever.
     */
    @PostMapping("/webhook")
    public ResponseEntity<Map<String, String>> webhook(
            @RequestBody String rawBody,
            @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature) {

        if (!gateway.verifyWebhookSignature(rawBody, signature)) {
            log.warn("Rejected webhook with invalid signature");
            return ResponseEntity.status(401).body(Map.of("status", "invalid signature"));
        }

        try {
            JsonNode root  = objectMapper.readTree(rawBody);
            String   event = root.path("event").asText();
            if (!"payment.captured".equals(event) && !"order.paid".equals(event)) {
                return ResponseEntity.ok(Map.of("status", "ignored"));
            }
            JsonNode payment = root.path("payload").path("payment").path("entity");
            String orderId   = payment.path("order_id").asText(null);
            String paymentId = payment.path("id").asText(null);
            if (orderId == null || paymentId == null) {
                return ResponseEntity.ok(Map.of("status", "ignored"));
            }
            bookingService.confirmPaymentFromWebhook(orderId, paymentId);
            return ResponseEntity.ok(Map.of("status", "processed"));

        } catch (BookingException e) {
            log.warn("Webhook business rejection: {}", e.getMessage());
            return ResponseEntity.ok(Map.of("status", "rejected", "reason", e.getMessage()));
        } catch (Exception e) {
            log.error("Webhook processing failed", e);
            return ResponseEntity.internalServerError().body(Map.of("status", "error")); // Razorpay retries
        }
    }
}
