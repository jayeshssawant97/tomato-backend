package com.tomato.backend.entity;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

// See also schema.sql: it stops two riders from ever holding the same order.
@Entity
@Table(name = "offers", indexes = {
        @Index(name = "ix_offer_order", columnList = "orderId"),
        @Index(name = "ix_offer_rider", columnList = "riderId, status")})
public class Offer {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private UUID orderId;

    @Column(nullable = false)
    private UUID riderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OfferStatus status = OfferStatus.PENDING;

    @Column(nullable = false)
    private double distanceMeters;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant expiresAt;

    private Instant closedAt;

    protected Offer() {}

    public Offer(UUID orderId, UUID riderId, double distanceMeters, Instant createdAt, Instant expiresAt) {
        this.orderId = orderId;
        this.riderId = riderId;
        this.distanceMeters = distanceMeters;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public void close(OfferStatus result) {
        if (status != OfferStatus.PENDING) {
            throw new IllegalStateException("Offer is already " + status);
        }
        status = result;
        closedAt = Instant.now();
    }

    public boolean isOpen() {
        return status == OfferStatus.PENDING && Instant.now().isBefore(expiresAt);
    }

    public UUID getId() { return id; }
    public UUID getOrderId() { return orderId; }
    public UUID getRiderId() { return riderId; }
    public OfferStatus getStatus() { return status; }
    public double getDistanceMeters() { return distanceMeters; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getClosedAt() { return closedAt; }
}