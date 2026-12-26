package com.tomato.backend.entity;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

// The dispatch queue: one row per order that needs a rider.
// It is saved together with the READY status, so a crash can never lose an order.
@Entity
@Table(name = "dispatch_jobs", indexes = @Index(name = "ix_job_run_at", columnList = "runAt"))
public class DispatchJob {

    @Id
    private UUID orderId;

    @Column(nullable = false)
    private Instant runAt;

    protected DispatchJob() {}
}