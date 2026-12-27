package com.tomato.backend.controller;

import com.tomato.backend.entity.Order;
import com.tomato.backend.entity.OrderStatus;
import com.tomato.backend.entity.PaymentStatus;
import com.tomato.backend.exception.ApiException;
import com.tomato.backend.security.AuthUser;
import com.tomato.backend.service.MockPaymentProvider;
import com.tomato.backend.service.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

// Stands in for a real payment page. Turn off with MOCK_PAYMENTS_ENABLED=false.
@RestController
@ConditionalOnProperty("app.payments.mock-enabled")
public class MockPaymentController {

    private final OrderService orderService;
    private final MockPaymentProvider provider;

    public MockPaymentController(OrderService orderService, MockPaymentProvider provider) {
        this.orderService = orderService;
        this.provider = provider;
    }

    public record PayResponse(String eventId, String message) {}

    @Operation(summary = "Customer: pay with the mock provider, which then calls the webhook")
    @PostMapping("/api/orders/{id}/pay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PreAuthorize("hasRole('CUSTOMER')")
    public PayResponse pay(@PathVariable UUID id, @AuthenticationPrincipal AuthUser user) {
        Order order = orderService.get(id, user);
        if (order.getPaymentStatus() != PaymentStatus.PENDING || order.getStatus() != OrderStatus.PLACED) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_PAYABLE", "This order is not waiting for payment");
        }
        String eventId = provider.charge(order.getId(), order.getTotal());
        return new PayResponse(eventId, "Payment started. The order is accepted once the webhook arrives.");
    }
}
