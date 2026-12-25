package com.tomato.backend.entity;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

// One row per processed webhook event. The primary key is the provider's event id,
// so the database itself refuses to process the same event twice.
@Entity
@Table(name = "payment_events")
public class PaymentEvent {

    @Id
    private String id;

    @Column(nullable = false)
    private UUID orderId;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false)
    private Instant receivedAt;

    protected PaymentEvent() {}
}