package com.tomato.backend.entity;
import com.tomato.backend.service.OrderChangeListener;
import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@EntityListeners(OrderChangeListener.class)
@Table(name = "orders",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_order_idempotency", columnNames = {"customerId", "idempotencyKey"}))
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private UUID customerId;

    @Column(nullable = false)
    private UUID restaurantId;

    // Set by dispatch when a rider accepts
    private UUID riderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OrderStatus status = OrderStatus.PLACED;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PaymentStatus paymentStatus = PaymentStatus.PENDING;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "order_items", joinColumns = @JoinColumn(name = "order_id"))
    private List<OrderItem> items = new ArrayList<>();

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal total;

    @Column(nullable = false)
    private double dropLat;

    @Column(nullable = false)
    private double dropLng;

    @Column(nullable = false)
    private String idempotencyKey;

    @Column(nullable = false, length = 64)
    private String requestHash;

    @Column(nullable = false)
    private Instant placedAt;

    private Instant acceptedAt;
    private Instant readyAt;
    private Instant pickedUpAt;
    private Instant deliveredAt;
    private Instant cancelledAt;

    protected Order() {}

    public Order(UUID customerId, UUID restaurantId, List<OrderItem> items,
                 double dropLat, double dropLng, String idempotencyKey, String requestHash) {
        this.customerId = customerId;
        this.restaurantId = restaurantId;
        this.items = new ArrayList<>(items);
        this.total = items.stream()
                .map(i -> i.price().multiply(BigDecimal.valueOf(i.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        this.dropLat = dropLat;
        this.dropLng = dropLng;
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash;
        this.placedAt = Instant.now();
    }

    // The only way to change status, so no code path can skip the state machine
    public void moveTo(OrderStatus next) {
        if (!status.canMoveTo(next)) {
            throw new IllegalStateException(status + " cannot move to " + next);
        }
        status = next;
        Instant now = Instant.now();
        switch (next) {
            case ACCEPTED -> acceptedAt = now;
            case READY -> readyAt = now;
            case PICKED_UP -> pickedUpAt = now;
            case DELIVERED -> deliveredAt = now;
            case CANCELLED -> cancelledAt = now;
            case PLACED -> { }
        }
    }

    public void setPaymentStatus(PaymentStatus paymentStatus) { this.paymentStatus = paymentStatus; }
    public void setRiderId(UUID riderId) { this.riderId = riderId; }

    public UUID getId() { return id; }
    public UUID getCustomerId() { return customerId; }
    public UUID getRestaurantId() { return restaurantId; }
    public UUID getRiderId() { return riderId; }
    public OrderStatus getStatus() { return status; }
    public PaymentStatus getPaymentStatus() { return paymentStatus; }
    public List<OrderItem> getItems() { return items; }
    public BigDecimal getTotal() { return total; }
    public double getDropLat() { return dropLat; }
    public double getDropLng() { return dropLng; }
    public String getRequestHash() { return requestHash; }
    public Instant getPlacedAt() { return placedAt; }
    public Instant getAcceptedAt() { return acceptedAt; }
    public Instant getReadyAt() { return readyAt; }
    public Instant getPickedUpAt() { return pickedUpAt; }
    public Instant getDeliveredAt() { return deliveredAt; }
    public Instant getCancelledAt() { return cancelledAt; }
}