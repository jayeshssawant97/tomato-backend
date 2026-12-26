package com.tomato.backend.dto;

import com.tomato.backend.entity.OrderStatus;

import java.time.Instant;
import java.util.UUID;

// Just the columns that tracking needs, read in one query
public record TrackedOrder(UUID id, OrderStatus status, UUID riderId, Instant acceptedAt,
                           double restaurantLat, double restaurantLng, double dropLat, double dropLng) {}