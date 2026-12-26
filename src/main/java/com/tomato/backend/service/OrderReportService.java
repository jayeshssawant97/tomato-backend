package com.tomato.backend.service;

import com.tomato.backend.dto.OrderReport;
import com.tomato.backend.dto.RiderPosition;
import com.tomato.backend.dto.TrackedOrder;
import com.tomato.backend.entity.*;
import com.tomato.backend.repository.OfferRepository;
import com.tomato.backend.repository.OrderRepository;
import com.tomato.backend.repository.RestaurantRepository;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class OrderReportService {

    private static final Duration LATE_AFTER = Duration.ofMinutes(5);
    private static final Limit MAX_ORDERS = Limit.of(500);

    private final OrderRepository orders;
    private final OfferRepository offers;
    private final RestaurantRepository restaurants;
    private final RiderLocationService locations;

    public OrderReportService(OrderRepository orders, OfferRepository offers,
                              RestaurantRepository restaurants, RiderLocationService locations) {
        this.orders = orders;
        this.offers = offers;
        this.restaurants = restaurants;
        this.locations = locations;
    }

    public OrderReport report(Order order) {
        return reports(List.of(order)).getFirst();
    }

    // The newest 500 orders placed since then that have at least one delay
    public List<OrderReport> delayedSince(Instant since) {
        return reports(orders.findByPlacedAtAfterOrderByPlacedAtDesc(since, MAX_ORDERS)).stream()
                .filter(r -> !r.delays().isEmpty()).toList();
    }

    // Loads offers and restaurants for all orders at once, not one query per order
    private List<OrderReport> reports(List<Order> list) {
        Map<UUID, List<Offer>> offersByOrder = offers.findByOrderIdIn(list.stream().map(Order::getId).toList())
                .stream().collect(Collectors.groupingBy(Offer::getOrderId));
        Map<UUID, Restaurant> restaurantsById = restaurants.findAllById(
                        list.stream().map(Order::getRestaurantId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Restaurant::getId, r -> r));

        Instant now = Instant.now();
        return list.stream().map(o -> build(o, restaurantsById.get(o.getRestaurantId()),
                offersByOrder.getOrDefault(o.getId(), List.of()), now)).toList();
    }

    private OrderReport build(Order o, Restaurant restaurant, List<Offer> orderOffers, Instant now) {
        boolean finished = o.getStatus() == OrderStatus.DELIVERED || o.getStatus() == OrderStatus.CANCELLED;
        RiderPosition rider = finished || o.getRiderId() == null ? null
                : locations.find(o.getRiderId()).orElse(null);
        Boolean riderOnline = finished || o.getRiderId() == null ? null : rider != null && rider.online();

        TrackedOrder tracked = new TrackedOrder(o.getId(), o.getStatus(), o.getRiderId(), o.getAcceptedAt(),
                restaurant.getLat(), restaurant.getLng(), o.getDropLat(), o.getDropLng());
        Duration left = EtaCalculator.remaining(tracked, rider, now);
        long minutesLate = minutesLate(o, tracked, left, now);

        return new OrderReport(o.getId(), o.getStatus(), o.getPaymentStatus(),
                o.getRestaurantId(), o.getRiderId(), riderOnline,
                o.getPlacedAt(), o.getAcceptedAt(), o.getReadyAt(),
                o.getPickedUpAt(), o.getDeliveredAt(), o.getCancelledAt(),
                left == null ? null : (int) Math.ceilDiv(left.toSeconds(), 60L),
                minutesLate > 0, minutesLate,
                DelayClassifier.classify(o, restaurant, orderOffers, rider, now));
    }

    // Compares with the estimate the customer got when the restaurant accepted the order
    private long minutesLate(Order o, TrackedOrder tracked, Duration left, Instant now) {
        if (o.getAcceptedAt() == null || o.getStatus() == OrderStatus.CANCELLED) {
            return 0;
        }
        TrackedOrder atAcceptance = new TrackedOrder(tracked.id(), OrderStatus.ACCEPTED, null, o.getAcceptedAt(),
                tracked.restaurantLat(), tracked.restaurantLng(), tracked.dropLat(), tracked.dropLng());
        Instant promised = o.getAcceptedAt()
                .plus(EtaCalculator.remaining(atAcceptance, null, o.getAcceptedAt()));
        Instant arrival = left == null ? o.getDeliveredAt() : now.plus(left);
        Duration late = Duration.between(promised, arrival);
        return late.compareTo(LATE_AFTER) > 0 ? late.toMinutes() : 0;
    }
}
