package com.tomato.backend.service;

import com.tomato.backend.dto.PaymentWebhookEvent;
import com.tomato.backend.security.WebhookSigner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.UUID;

// Behaves like a real provider: signs an event and sends it over HTTP, after our API has answered
@Service
public class MockPaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(MockPaymentProvider.class);
    private static final int MAX_ATTEMPTS = 3;

    private final WebhookSigner signer;
    private final ObjectMapper objectMapper;
    private final Environment environment;
    private final RestClient http = RestClient.create();

    public MockPaymentProvider(WebhookSigner signer, ObjectMapper objectMapper, Environment environment) {
        this.signer = signer;
        this.objectMapper = objectMapper;
        this.environment = environment;
    }

    public String charge(UUID orderId, BigDecimal amount) {
        String eventId = "evt_" + UUID.randomUUID();
        byte[] body = objectMapper.writeValueAsBytes(new PaymentWebhookEvent(
                eventId, "payment.succeeded", new PaymentWebhookEvent.Data(orderId, amount)));
        Thread.startVirtualThread(() -> send(eventId, body));
        return eventId;
    }

    private void send(String eventId, byte[] body) {
        String url = "http://localhost:" + environment.getProperty("local.server.port") + "/api/payments/webhook";
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                Thread.sleep(500L * attempt);
                http.post().uri(url)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signer.sign(body))
                        .body(body)
                        .retrieve()
                        .toBodilessEntity();
                return;
            } catch (RestClientException e) {
                log.warn("Webhook {} attempt {} failed: {}", eventId, attempt, e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}