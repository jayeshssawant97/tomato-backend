package com.tomato.backend.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

// Header format: X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>
@Component
public class WebhookSigner {

    private static final long TOLERANCE_SECONDS = 300;

    private final SecretKeySpec key;

    public WebhookSigner(@Value("${app.payments.webhook-secret}") String secret) {
        if (secret.isBlank()) {
            throw new IllegalStateException("PAYMENT_WEBHOOK_SECRET must not be blank");
        }
        this.key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    public String sign(byte[] rawBody) {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(hmac(timestamp, rawBody));
    }

    public boolean isValid(String header, byte[] rawBody) {
        if (header == null) {
            return false;
        }
        String timestamp = null;
        String signature = null;
        for (String part : header.split(",")) {
            String[] pair = part.trim().split("=", 2);
            if (pair.length == 2 && pair[0].equals("t")) timestamp = pair[1];
            if (pair.length == 2 && pair[0].equals("v1")) signature = pair[1];
        }
        if (timestamp == null || signature == null) {
            return false;
        }
        try {
            // An old timestamp means someone may be replaying a captured request
            long age = Instant.now().getEpochSecond() - Long.parseLong(timestamp);
            if (age > TOLERANCE_SECONDS || age < -TOLERANCE_SECONDS) {
                return false;
            }
            // isEqual takes the same time for any mismatch, so it leaks nothing about the signature
            return MessageDigest.isEqual(hmac(timestamp, rawBody), HexFormat.of().parseHex(signature));
        } catch (IllegalArgumentException e) {
            return false; // timestamp is not a number, or signature is not hex
        }
    }

    private byte[] hmac(String timestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(rawBody);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}