package com.tomato.backend.entity;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "menu_items", indexes = @Index(name = "idx_menu_restaurant", columnList = "restaurantId"))
public class MenuItem {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private UUID restaurantId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal price;

    protected MenuItem() {}

    public MenuItem(UUID restaurantId, String name, BigDecimal price) {
        this.restaurantId = restaurantId;
        this.name = name;
        this.price = price;
    }

    public UUID getId() { return id; }
    public UUID getRestaurantId() { return restaurantId; }
    public String getName() { return name; }
    public BigDecimal getPrice() { return price; }
}