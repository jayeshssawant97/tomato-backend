package com.tomato.backend.controller;

import com.tomato.backend.security.AuthUser;
import com.tomato.backend.service.OrderService;
import com.tomato.backend.service.TrackingService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

@RestController
public class TrackingController {

    private final OrderService orderService;
    private final TrackingService trackingService;

    public TrackingController(OrderService orderService, TrackingService trackingService) {
        this.orderService = orderService;
        this.trackingService = trackingService;
    }

    // Server-Sent Events: the connection stays open and we keep writing updates to it
    @Operation(summary = "Follow an order live (Server-Sent Events). Browsers may send the token as ?token=")
    @GetMapping("/api/orders/{id}/track")
    public ResponseEntity<SseEmitter> track(@PathVariable UUID id, @AuthenticationPrincipal AuthUser user) {
        orderService.get(id, user); // 404 or 403 if this user may not see the order
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering", "no") // tells nginx-style proxies not to hold events back
                .body(trackingService.track(id));
    }
}
