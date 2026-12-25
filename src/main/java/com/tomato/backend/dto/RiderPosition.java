package com.tomato.backend.dto;

import java.time.Instant;
import java.util.UUID;

// The last position we know. When online is false, it is old.
public record RiderPosition(UUID riderId, double lat, double lng, boolean online, Instant lastSeen) {}