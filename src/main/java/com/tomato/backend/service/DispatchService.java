package com.tomato.backend.service;

import com.tomato.backend.dto.NearbyRider;
import com.tomato.backend.entity.*;
import com.tomato.backend.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

// Finds riders for READY orders. Locks are always taken in the order job -> order -> rider,
// and only one rider per transaction, so workers cannot deadlock.
@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private static final Duration NO_RIDER_RETRY = Duration.ofSeconds(2);
    private static final Duration ERROR_RETRY = Duration.ofSeconds(5);

    private final DispatchJobRepository jobs;
    private final OrderRepository orders;
    private final OfferRepository offers;
    private final RiderLoadRepository loads;
    private final RestaurantRepository restaurants;
    private final RiderLocationService locations;
    private final TransactionTemplate transaction;
    private final double radiusMeters;
    private final Duration offerTimeout;
    private final Duration retryCooldown;
    private final int riderCapacity;

    public DispatchService(DispatchJobRepository jobs, OrderRepository orders, OfferRepository offers,
                           RiderLoadRepository loads, RestaurantRepository restaurants,
                           RiderLocationService locations, TransactionTemplate transaction,
                           @Value("${app.dispatch.radius-km}") double radiusKm,
                           @Value("${app.dispatch.offer-timeout}") Duration offerTimeout,
                           @Value("${app.dispatch.retry-cooldown}") Duration retryCooldown,
                           @Value("${app.dispatch.rider-capacity}") int riderCapacity) {
        this.jobs = jobs;
        this.orders = orders;
        this.offers = offers;
        this.loads = loads;
        this.restaurants = restaurants;
        this.locations = locations;
        this.transaction = transaction;
        this.radiusMeters = radiusKm * 1000;
        this.offerTimeout = offerTimeout;
        this.retryCooldown = retryCooldown;
        this.riderCapacity = riderCapacity;
    }

    // Handles one due job. Returns false when there is nothing to do.
    public boolean dispatchNext() {
        UUID[] claimed = new UUID[1];
        try {
            return Boolean.TRUE.equals(transaction.execute(status -> {
                Optional<UUID> orderId = jobs.claimDue(Instant.now());
                if (orderId.isEmpty()) {
                    return false;
                }
                claimed[0] = orderId.get();
                dispatch(orderId.get());
                return true;
            }));
        } catch (RuntimeException e) {
            if (claimed[0] == null) {
                throw e;
            }
            // Everything rolled back. Try this order again later, and let the others continue.
            log.error("Dispatch of order {} failed", claimed[0], e);
            jobs.reschedule(claimed[0], Instant.now().plus(ERROR_RETRY));
            return true;
        }
    }

    private void dispatch(UUID orderId) {
        Order order = orders.findForUpdate(orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.READY || order.getRiderId() != null) {
            jobs.finish(orderId); // accepted by a rider, or cancelled
            return;
        }

        Instant now = Instant.now();
        Optional<Offer> pending = offers.findByOrderIdAndStatus(orderId, OfferStatus.PENDING);
        if (pending.isPresent()) {
            Offer offer = pending.get();
            if (offer.isOpen()) {
                jobs.reschedule(orderId, offer.getExpiresAt());
            } else {
                // Commit this first. The next run, right away, looks for another rider.
                offer.close(OfferStatus.EXPIRED);
                loads.release(offer.getRiderId());
                jobs.reschedule(orderId, now);
            }
            return;
        }

        Optional<NearbyRider> nearest = findNearestAvailable(order, now);
        if (nearest.isEmpty()) {
            jobs.reschedule(orderId, now.plus(NO_RIDER_RETRY));
            return;
        }
        NearbyRider rider = nearest.get();
        if (loads.reserve(rider.riderId(), riderCapacity) == 0) {
            jobs.reschedule(orderId, now); // another worker took the last place: search again
            return;
        }
        Offer offer = offers.save(new Offer(orderId, rider.riderId(), rider.distanceMeters(),
                now, now.plus(offerTimeout)));
        jobs.reschedule(orderId, offer.getExpiresAt());
    }

    private Optional<NearbyRider> findNearestAvailable(Order order, Instant now) {
        Restaurant restaurant = restaurants.findById(order.getRestaurantId()).orElseThrow();
        Set<UUID> refused = offers.findRefusedSince(order.getId(), now.minus(retryCooldown));

        // 50 is nearly always enough. Look further only when all of them are busy.
        for (int limit : new int[]{50, 1000}) {
            List<NearbyRider> nearby = locations.nearby(
                    restaurant.getLat(), restaurant.getLng(), radiusMeters, limit);
            Set<UUID> unavailable = new HashSet<>(refused);
            unavailable.addAll(loads.findFull(nearby.stream().map(NearbyRider::riderId).toList()));

            Optional<NearbyRider> found = nearby.stream()
                    .filter(r -> !unavailable.contains(r.riderId())).findFirst();
            if (found.isPresent() || nearby.size() < limit) {
                return found;
            }
        }
        return Optional.empty();
    }
}