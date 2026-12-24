package com.tomato.backend.dto;

import com.tomato.backend.entity.Order;
import com.tomato.backend.entity.OrderItem;
import com.tomato.backend.entity.OrderStatus;
import com.tomato.backend.entity.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderResponse(
        UUID id, OrderStatus status, PaymentStatus paymentStatus, BigDecimal total,
        UUID customerId, UUID restaurantId, UUID riderId,
        List<OrderItem> items, Location dropoff,
        Instant placedAt, Instant acceptedAt, Instant readyAt,
        Instant pickedUpAt, Instant deliveredAt, Instant cancelledAt) {

    public static OrderResponse from(Order o) {
        return new OrderResponse(
                o.getId(), o.getStatus(), o.getPaymentStatus(), o.getTotal(),
                o.getCustomerId(), o.getRestaurantId(), o.getRiderId(),
                List.copyOf(o.getItems()), new Location(o.getDropLat(), o.getDropLng()),
                o.getPlacedAt(), o.getAcceptedAt(), o.getReadyAt(),
                o.getPickedUpAt(), o.getDeliveredAt(), o.getCancelledAt());
    }
}