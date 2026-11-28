package com.tbs.ticketbooking.controller;

import com.tbs.ticketbooking.service.payment.MockPaymentGateway;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Stands in for the Razorpay checkout popup when payment.provider=mock.
 * The bean does not exist at all when the real gateway is configured.
 */
@RestController
@RequestMapping("/api/payments/mock")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "payment.provider", havingValue = "mock", matchIfMissing = true)
public class MockPaymentController {

    private final MockPaymentGateway mockGateway;

    /** POST /api/payments/mock/checkout  {"orderId": "..."} → signed payment, like Razorpay's handler response */
    @PostMapping("/checkout")
    public ResponseEntity<MockPaymentGateway.SimulatedPayment> checkout(@RequestBody Map<String, String> body) {
        String orderId = body.get("orderId");
        if (orderId == null || orderId.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(mockGateway.simulateSuccessfulPayment(orderId));
    }
}
