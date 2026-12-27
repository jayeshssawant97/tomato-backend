package com.tomato.backend.controller;

import com.tomato.backend.dto.Location;
import com.tomato.backend.dto.NearbyRider;
import com.tomato.backend.dto.RiderPosition;
import com.tomato.backend.exception.ApiException;
import com.tomato.backend.service.RiderLocationService;
import com.tomato.backend.service.RequestDispatcher;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
public class RiderController {

    private final RiderLocationService locations;
    private final RequestDispatcher dispatcher;

    public RiderController(RiderLocationService locations, RequestDispatcher dispatcher) {
        this.locations = locations;
        this.dispatcher = dispatcher;
    }

    public record NearbyResponse(List<NearbyRider> riders) {}

    // The rider app calls this every 5 seconds
    @Operation(summary = "Rider: send my position (every 5 seconds; offline after 60 silent seconds)")
    @PostMapping("/{id}/location")
    @PreAuthorize("hasRole('RIDER') and #id == principal.id()")
    public RiderPosition ping(@PathVariable UUID id, @Valid @RequestBody Location location) {
        RiderPosition position = locations.ping(id, location.lat(), location.lng());
        dispatcher.runSometimes();
        return position;
    }

    @Operation(summary = "Rider or admin: a rider's last position")
    @GetMapping("/{id}/location")
    @PreAuthorize("hasRole('ADMIN') or (hasRole('RIDER') and #id == principal.id())")
    public RiderPosition get(@PathVariable UUID id) {
        return locations.find(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                "LOCATION_NOT_FOUND", "This rider has not sent a location in the last day"));
    }

    @Operation(summary = "Admin: online riders near a point, nearest first")
    @GetMapping("/nearby")
    @PreAuthorize("hasRole('ADMIN')")
    public NearbyResponse nearby(
            @RequestParam @DecimalMin("-85") @DecimalMax("85") double lat,
            @RequestParam @DecimalMin("-180") @DecimalMax("180") double lng,
            @RequestParam(name = "radius_km", defaultValue = "5") @DecimalMin("0.1") @DecimalMax("50") double radiusKm,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return new NearbyResponse(locations.nearby(lat, lng, radiusKm * 1000, limit));
    }
}
