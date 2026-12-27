package com.tomato.backend.controller;

import com.tomato.backend.dto.CreateOrderRequest;
import com.tomato.backend.dto.OrderResponse;
import com.tomato.backend.entity.OrderStatus;
import com.tomato.backend.security.AuthUser;
import com.tomato.backend.service.OrderService;
import com.tomato.backend.service.RequestDispatcher;
import io.swagger.v3.oas.annotations.Operation;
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
    private final RequestDispatcher dispatcher;

    public OrderController(OrderService orderService, RequestDispatcher dispatcher) {
        this.orderService = orderService;
        this.dispatcher = dispatcher;
    }

    public record StatusRequest(@NotNull OrderStatus status) {}

    @Operation(summary = "Customer: place an order. Repeating the same Idempotency-Key returns the same order")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderResponse create(
            @AuthenticationPrincipal AuthUser user,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request) {
        return OrderResponse.from(orderService.create(user.id(), idempotencyKey, request));
    }

    @Operation(summary = "Get one of my orders")
    @GetMapping("/{id}")
    public OrderResponse get(@PathVariable UUID id, @AuthenticationPrincipal AuthUser user) {
        return OrderResponse.from(orderService.get(id, user));
    }

    @Operation(summary = "Change the status. Restaurant: ACCEPTED, READY. Rider: PICKED_UP, DELIVERED. Customer or restaurant: CANCELLED")
    @PostMapping("/{id}/status")
    public OrderResponse changeStatus(
            @PathVariable UUID id,
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody StatusRequest request) {
        OrderResponse changed = OrderResponse.from(orderService.changeStatus(id, request.status(), user));
        dispatcher.runNow(); // the order may need a rider now, or a rider may be free again
        return changed;
    }
}
