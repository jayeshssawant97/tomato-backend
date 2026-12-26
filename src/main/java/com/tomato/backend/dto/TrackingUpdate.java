package com.tomato.backend.dto;

import com.tomato.backend.entity.OrderStatus;

import java.time.Instant;
import java.util.UUID;

// rider is null until one accepts. The ETA is null once the order is delivered or cancelled.
public record TrackingUpdate(UUID orderId, OrderStatus status, Rider rider,
                             Integer etaMinutes, Instant estimatedDeliveryAt, Instant updatedAt) {

    // lat and lng are null if the rider's position is unknown
    public record Rider(UUID id, Double lat, Double lng, boolean online, Instant lastSeen) {}
}