package com.tomato.backend.service;

import com.tomato.backend.dto.RiderPosition;
import com.tomato.backend.dto.TrackedOrder;
import com.tomato.backend.dto.TrackingUpdate;
import com.tomato.backend.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

// Every ping and every order change puts an id on the Redis channel "tracking". Each app instance
// hears all of them and wakes the customers it serves, who then get the current state.
// Each customer has their own virtual thread, so one slow phone never delays the others.
@Service
public class TrackingService implements MessageListener {

    public static final String CHANNEL = "tracking";

    private static final Logger log = LoggerFactory.getLogger(TrackingService.class);
    // Sent even without news: keeps the connection open and corrects any missed message
    private static final long REFRESH_SECONDS = 10;

    private final OrderRepository orders;
    private final RiderLocationService locations;
    private final Duration maxConnection;
    private final Set<Tracker> trackers = ConcurrentHashMap.newKeySet();

    public TrackingService(OrderRepository orders, RiderLocationService locations,
                           @Value("${app.tracking.max-connection}") Duration maxConnection) {
        this.orders = orders;
        this.locations = locations;
        this.maxConnection = maxConnection;
    }

    private static class Tracker {
        final UUID orderId;
        final SseEmitter emitter = new SseEmitter(0L); // no time limit
        final Semaphore news = new Semaphore(1);       // 1: send the current state immediately
        volatile UUID riderId;
        volatile boolean closed;

        Tracker(UUID orderId) {
            this.orderId = orderId;
        }

        void close() {
            closed = true;
            news.release();
        }
    }

    // The caller must have checked that this user may see the order
    public SseEmitter track(UUID orderId) {
        Tracker tracker = new Tracker(orderId);
        tracker.emitter.onCompletion(tracker::close);
        tracker.emitter.onError(e -> tracker.close());
        trackers.add(tracker);
        Thread.startVirtualThread(() -> run(tracker));
        return tracker.emitter;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        UUID id = UUID.fromString(new String(message.getBody(), StandardCharsets.UTF_8));
        for (Tracker tracker : trackers) {
            if (id.equals(tracker.orderId) || id.equals(tracker.riderId)) {
                tracker.news.release();
            }
        }
    }

    // Runs before the web server stops, which would otherwise wait for these open connections
    @EventListener(ContextClosedEvent.class)
    public void closeAll() {
        trackers.forEach(tracker -> {
            tracker.close();
            tracker.emitter.complete();
        });
    }

    private void run(Tracker tracker) {
        // Ends the stream cleanly before the platform would cut it. Browsers reconnect by themselves.
        Instant end = maxConnection.isZero() ? Instant.MAX : Instant.now().plus(maxConnection);
        try {
            while (Instant.now().isBefore(end)) {
                tracker.news.tryAcquire(REFRESH_SECONDS, TimeUnit.SECONDS);
                tracker.news.drainPermits(); // several changes at once need only one update
                if (tracker.closed) {
                    return;
                }
                TrackingUpdate update;
                try {
                    update = currentState(tracker);
                } catch (RuntimeException e) {
                    log.warn("Tracking of order {} skipped an update: {}", tracker.orderId, e.getMessage());
                    continue;
                }
                tracker.emitter.send(SseEmitter.event().reconnectTime(3000)
                        .data(update, MediaType.APPLICATION_JSON));
                if (update.etaMinutes() == null) {
                    tracker.emitter.complete(); // delivered or cancelled: nothing more to follow
                    return;
                }
            }
            tracker.emitter.complete();
        } catch (IOException | IllegalStateException e) {
            // The customer closed the page
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            trackers.remove(tracker);
        }
    }

    private TrackingUpdate currentState(Tracker tracker) {
        TrackedOrder order = orders.findTracked(tracker.orderId).orElseThrow();
        tracker.riderId = order.riderId();

        RiderPosition position = order.riderId() == null ? null : locations.find(order.riderId()).orElse(null);
        TrackingUpdate.Rider rider = order.riderId() == null ? null
                : position == null ? new TrackingUpdate.Rider(order.riderId(), null, null, false, null)
                : new TrackingUpdate.Rider(order.riderId(), position.lat(), position.lng(),
                        position.online(), position.lastSeen());

        Instant now = Instant.now();
        Duration left = EtaCalculator.remaining(order, position, now);
        return new TrackingUpdate(order.id(), order.status(), rider,
                left == null ? null : (int) Math.ceilDiv(left.toSeconds(), 60L),
                left == null ? null : now.plus(left), now);
    }
}
