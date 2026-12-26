package com.tomato.backend.service;

import com.tomato.backend.entity.Order;
import jakarta.persistence.PostUpdate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

// Hibernate calls this whenever an order is updated, so no code path can forget to announce a change
@Component
public class OrderChangeListener {

    private static final Logger log = LoggerFactory.getLogger(OrderChangeListener.class);

    private final StringRedisTemplate redis;

    public OrderChangeListener(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @PostUpdate
    public void changed(Order order) {
        // Announce only after the commit, when everyone can read the new state
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    redis.convertAndSend(TrackingService.CHANNEL, order.getId().toString());
                } catch (RuntimeException e) {
                    // The order itself is saved. Trackers catch up on their next regular refresh.
                    log.warn("Could not announce change of order {}: {}", order.getId(), e.getMessage());
                }
            }
        });
    }
}