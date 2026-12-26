package com.tomato.backend.service;

import com.tomato.backend.dto.DelayReason;
import com.tomato.backend.dto.OrderReport.Delay;
import com.tomato.backend.dto.RiderPosition;
import com.tomato.backend.entity.*;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

// Compares each stage of an order with the time it should take. Pure rules, no AI:
// the same timestamps always give the same reasons.
public final class DelayClassifier {

    private static final long PAYMENT_SECONDS = 2 * 60;
    private static final long FIND_RIDER_SECONDS = 15;
    private static final long TRAVEL_SLACK_SECONDS = 5 * 60;

    private DelayClassifier() {}

    // rider is the last known position of the order's rider, or null
    public static List<Delay> classify(Order order, Restaurant restaurant, List<Offer> offers,
                                       RiderPosition rider, Instant now) {
        if (order.getStatus() == OrderStatus.CANCELLED) {
            return List.of();
        }
        List<Lost> lost = new ArrayList<>();

        // An unpaid order is always blocked, so it counts from the first second
        long paymentLimit = order.getAcceptedAt() == null ? 0 : PAYMENT_SECONDS;
        check(lost, DelayReason.PAYMENT_PENDING, order.getPlacedAt(), order.getAcceptedAt(), now, paymentLimit);

        check(lost, DelayReason.RESTAURANT_SLOW_PREP, order.getAcceptedAt(), order.getReadyAt(), now,
                EtaCalculator.COOKING_SECONDS);

        Offer accepted = offers.stream()
                .filter(o -> o.getStatus() == OfferStatus.ACCEPTED).findFirst().orElse(null);
        boolean refused = offers.stream().anyMatch(o ->
                o.getStatus() == OfferStatus.DECLINED || o.getStatus() == OfferStatus.EXPIRED);
        check(lost, refused ? DelayReason.RIDER_NOT_ACCEPTING : DelayReason.NO_RIDER_AVAILABLE,
                order.getReadyAt(), searchEnd(accepted, offers, refused), now, FIND_RIDER_SECONDS);

        if (accepted != null) {
            long travel = EtaCalculator.travelTime(accepted.getDistanceMeters());
            check(lost, DelayReason.RIDER_SLOW_PICKUP, accepted.getClosedAt(), order.getPickedUpAt(), now,
                    travel + TRAVEL_SLACK_SECONDS);
        }
        long trip = EtaCalculator.travel(restaurant.getLat(), restaurant.getLng(),
                order.getDropLat(), order.getDropLng());
        check(lost, DelayReason.RIDER_SLOW_DELIVERY, order.getPickedUpAt(), order.getDeliveredAt(), now,
                trip + TRAVEL_SLACK_SECONDS);

        if (order.getStatus() != OrderStatus.DELIVERED && rider != null && !rider.online()) {
            lost.add(new Lost(DelayReason.RIDER_OFFLINE, Duration.between(rider.lastSeen(), now).toSeconds()));
        }

        return lost.stream()
                .sorted(Comparator.comparingLong(Lost::seconds).reversed())
                .map(l -> new Delay(l.reason(), l.seconds() / 60, l.reason().explanation()))
                .toList();
    }

    private record Lost(DelayReason reason, long seconds) {}

    // The search ends when a rider accepts. If nobody has refused yet, it ends with the first offer,
    // because from then on a rider is available and just needs a moment to answer.
    private static Instant searchEnd(Offer accepted, List<Offer> offers, boolean refused) {
        if (!refused) {
            return offers.stream().map(Offer::getCreatedAt).min(Comparator.naturalOrder()).orElse(null);
        }
        return accepted == null ? null : accepted.getClosedAt();
    }

    // A stage that has started but not ended is measured until now
    private static void check(List<Lost> lost, DelayReason reason, Instant start, Instant end,
                              Instant now, long allowedSeconds) {
        if (start == null) {
            return;
        }
        long extra = Duration.between(start, end == null ? now : end).toSeconds() - allowedSeconds;
        if (extra > 0) {
            lost.add(new Lost(reason, extra));
        }
    }
}
