package com.tomato.backend.entity;

import jakarta.persistence.*;

import java.util.UUID;

@Entity
@Table(name = "restaurants")
public class Restaurant {

    // Same id as the restaurant's user account
    @Id
    private UUID id;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private double lat;

    @Column(nullable = false)
    private double lng;

    protected Restaurant() {}

    public Restaurant(UUID id, String name, double lat, double lng) {
        this.id = id;
        this.name = name;
        this.lat = lat;
        this.lng = lng;
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public double getLat() { return lat; }
    public double getLng() { return lng; }
}