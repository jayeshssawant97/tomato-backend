package com.tomato.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.math.BigDecimal;
import java.util.UUID;

// Name and price are copied from the menu, so later menu changes never alter old orders
@Embeddable
public record OrderItem(
        @Column(nullable = false) UUID menuItemId,
        @Column(nullable = false) String name,
        @Column(nullable = false, precision = 10, scale = 2) BigDecimal price,
        @Column(nullable = false) int quantity) {}