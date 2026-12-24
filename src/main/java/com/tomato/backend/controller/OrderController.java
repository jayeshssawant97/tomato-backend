package com.tomato.backend.controller;

import com.tomato.backend.dto.CreateOrderRequest;
import com.tomato.backend.dto.OrderResponse;
import com.tomato.backend.entity.OrderStatus;
import com.tomato.backend.security.AuthUser;
import com.tomato.backend.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    public record StatusRequest(@NotNull OrderStatus status) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderResponse create(
            @AuthenticationPrincipal AuthUser user,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request) {
        return OrderResponse.from(orderService.create(user.id(), idempotencyKey, request));
    }

    @GetMapping("/{id}")
    public OrderResponse get(@PathVariable UUID id, @AuthenticationPrincipal AuthUser user) {
        return OrderResponse.from(orderService.get(id, user));
    }

    @PostMapping("/{id}/status")
    public OrderResponse changeStatus(
            @PathVariable UUID id,
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody StatusRequest request) {
        return OrderResponse.from(orderService.changeStatus(id, request.status(), user));
    }
}