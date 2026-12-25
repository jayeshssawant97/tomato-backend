package com.tomato.backend.dto;

import java.util.UUID;

public record NearbyRider(UUID riderId, double distanceMeters) {}