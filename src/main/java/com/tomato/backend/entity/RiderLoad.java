package com.tomato.backend.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.Check;

import java.util.UUID;

// How many orders a rider holds: open offers plus accepted orders not yet delivered.
// The row is created on the rider's first offer.
@Entity
@Table(name = "rider_loads")
@Check(name = "ck_rider_capacity", constraints = "active_orders between 0 and capacity")
public class RiderLoad {

    @Id
    private UUID riderId;

    @Column(nullable = false)
    private int capacity;

    @Column(nullable = false)
    private int activeOrders;

    protected RiderLoad() {}
}