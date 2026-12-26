package com.tomato.backend.service;

import com.tomato.backend.dto.RiderPosition;
import com.tomato.backend.dto.TrackedOrder;

import java.time.Duration;
import java.time.Instant;

// A simple estimate: remaining cooking time + rider to restaurant + restaurant to customer
public final class EtaCalculator {

    private static final double METERS_PER_SECOND = 25 / 3.6; // 25 km/h in city traffic
    private static final double ROAD_FACTOR = 1.3;            // roads are longer than a straight line
    static final long COOKING_SECONDS = 15 * 60;
    private static final long FIND_RIDER_SECONDS = 5 * 60;    // used while no rider is known
    private static final long HANDOVER_SECONDS = 2 * 60;      // parking, stairs, doorbell

    private EtaCalculator() {}

    // rider may be null. Returns null when the order is finished.
    public static Duration remaining(TrackedOrder order, RiderPosition rider, Instant now) {
        long toCustomer = travel(order.restaurantLat(), order.restaurantLng(), order.dropLat(), order.dropLng());
        long toRestaurant = rider == null ? FIND_RIDER_SECONDS
                : travel(rider.lat(), rider.lng(), order.restaurantLat(), order.restaurantLng());

        long seconds = switch (order.status()) {
            case PLACED -> COOKING_SECONDS + FIND_RIDER_SECONDS + toCustomer;
            case ACCEPTED -> cookingLeft(order, now) + FIND_RIDER_SECONDS + toCustomer;
            case READY -> toRestaurant + toCustomer;
            case PICKED_UP -> rider == null ? toCustomer
                    : travel(rider.lat(), rider.lng(), order.dropLat(), order.dropLng());
            case DELIVERED, CANCELLED -> -1;
        };
        return seconds < 0 ? null : Duration.ofSeconds(seconds + HANDOVER_SECONDS);
    }

    private static long cookingLeft(TrackedOrder order, Instant now) {
        return Math.max(0, COOKING_SECONDS - Duration.between(order.acceptedAt(), now).toSeconds());
    }

    static long travel(double lat1, double lng1, double lat2, double lng2) {
        return travelTime(distanceMeters(lat1, lng1, lat2, lng2));
    }

    static long travelTime(double straightLineMeters) {
        return Math.round(straightLineMeters * ROAD_FACTOR / METERS_PER_SECOND);
    }

    // Haversine formula: distance between two points on a sphere
    static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLng / 2), 2);
        return 2 * 6_371_000 * Math.asin(Math.sqrt(a));
    }
}
