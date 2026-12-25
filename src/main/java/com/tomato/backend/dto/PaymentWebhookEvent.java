package com.tomato.backend.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentWebhookEvent(String id, String type, Data data) {

    public record Data(UUID orderId, BigDecimal amount) {}
}