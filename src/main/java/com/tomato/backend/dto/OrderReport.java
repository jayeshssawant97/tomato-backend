package com.tomato.backend.dto;

import com.tomato.backend.entity.OrderStatus;
import com.tomato.backend.entity.PaymentStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

// Everything support may say about an order. All of it comes from the database and Redis.
public record OrderReport(
        UUID orderId, OrderStatus status, PaymentStatus paymentStatus,
        UUID restaurantId, UUID riderId, Boolean riderOnline,
        Instant placedAt, Instant acceptedAt, Instant readyAt,
        Instant pickedUpAt, Instant deliveredAt, Instant cancelledAt,
        Integer etaMinutes, boolean late, long minutesLate,
        List<Delay> delays) {

    // The biggest delay comes first in the list
    public record Delay(DelayReason reason, long minutes, String explanation) {}
}
