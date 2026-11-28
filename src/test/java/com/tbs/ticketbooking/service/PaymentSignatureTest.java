package com.tbs.ticketbooking.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tbs.ticketbooking.service.payment.HmacUtil;
import com.tbs.ticketbooking.service.payment.RazorpayPaymentGateway;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Verifies we implement Razorpay's signature scheme exactly. */
class PaymentSignatureTest {

    private final RazorpayPaymentGateway gw =
        new RazorpayPaymentGateway("rzp_test_key", "key_secret", "hook_secret", new ObjectMapper());

    @Test
    void hmacMatchesKnownVector() {
        // RFC 4231-style sanity check against a precomputed HMAC-SHA256
        assertThat(HmacUtil.sha256Hex("key", "The quick brown fox jumps over the lazy dog"))
            .isEqualTo("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8");
    }

    @Test
    void paymentSignature_isHmacOfOrderPipePayment() {
        String sig = HmacUtil.sha256Hex("key_secret", "order_ABC|pay_XYZ");
        assertThat(gw.verifyPaymentSignature("order_ABC", "pay_XYZ", sig)).isTrue();
        assertThat(gw.verifyPaymentSignature("order_ABC", "pay_OTHER", sig)).isFalse();
        assertThat(gw.verifyPaymentSignature("order_ABC", "pay_XYZ", sig.toUpperCase())).isTrue();
        assertThat(gw.verifyPaymentSignature("order_ABC", "pay_XYZ", null)).isFalse();
    }

    @Test
    void webhookSignature_isHmacOfRawBody() {
        String body = "{\"event\":\"payment.captured\"}";
        String sig = HmacUtil.sha256Hex("hook_secret", body);
        assertThat(gw.verifyWebhookSignature(body, sig)).isTrue();
        assertThat(gw.verifyWebhookSignature(body + " ", sig)).isFalse();
    }

    @Test
    void razorpayWithoutKeys_failsFastAtStartup() {
        assertThatThrownBy(() -> new RazorpayPaymentGateway("", "", "", new ObjectMapper()))
            .isInstanceOf(IllegalStateException.class);
    }
}
