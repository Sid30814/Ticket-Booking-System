package com.tbs.ticketbooking.service.payment;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/** HMAC-SHA256 helpers used for Razorpay-style signatures. */
public final class HmacUtil {

    private HmacUtil() {}

    public static String sha256Hex(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC computation failed", e);
        }
    }

    /** Constant-time comparison so signature checks don't leak timing info. */
    public static boolean matches(String secret, String data, String signature) {
        if (secret == null || secret.isBlank() || data == null || signature == null) {
            return false;
        }
        byte[] expected = sha256Hex(secret, data).getBytes(StandardCharsets.UTF_8);
        byte[] actual   = signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }
}
