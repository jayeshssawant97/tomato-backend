package com.tomato.backend.controller;

import com.tomato.backend.dto.Location;
import com.tomato.backend.service.EvalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

// Exists only when EVAL_ENABLED=true. Anyone can create accounts here, so never enable it for real users.
@RestController
@ConditionalOnProperty("app.eval.enabled")
public class EvalController {

    private final EvalService evalService;

    public EvalController(EvalService evalService) {
        this.evalService = evalService;
    }

    public record ActorsRequest(
            @Min(0) @Max(1000) int riders,
            @Min(0) @Max(1000) int restaurants,
            @Min(0) @Max(1000) int customers,
            @NotNull @Valid Location near,
            @Min(1) @Max(20) Integer riderCapacity) {}

    public record RiderActor(UUID id, String token, int capacity) {}
    public record Actor(UUID id, String token) {}
    public record ActorsResponse(List<RiderActor> riders, List<Actor> restaurants, List<Actor> customers) {}

    @Operation(summary = "Test hook: create riders, restaurants (with a menu) and customers with tokens")
    @SecurityRequirements
    @PostMapping("/api/eval/actors")
    public ActorsResponse create(@Valid @RequestBody ActorsRequest request) {
        int capacity = request.riderCapacity() == null ? 2 : request.riderCapacity();
        return new ActorsResponse(
                evalService.createRiders(request.riders(), capacity).stream()
                        .map(u -> new RiderActor(u.getId(), evalService.token(u), capacity)).toList(),
                evalService.createRestaurants(request.restaurants(), request.near()).stream()
                        .map(u -> new Actor(u.getId(), evalService.token(u))).toList(),
                evalService.createCustomers(request.customers()).stream()
                        .map(u -> new Actor(u.getId(), evalService.token(u))).toList());
    }
}
