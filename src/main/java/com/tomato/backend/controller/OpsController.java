package com.tomato.backend.controller;

import com.tomato.backend.dto.DelayReason;
import com.tomato.backend.dto.OrderReport;
import com.tomato.backend.service.OrderReportService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/ops")
@PreAuthorize("hasRole('ADMIN')")
public class OpsController {

    private final OrderReportService reports;

    public OpsController(OrderReportService reports) {
        this.reports = reports;
    }

    // counts uses each order's main reason, so every order is counted once
    public record DelaysResponse(Map<DelayReason, Long> counts, List<OrderReport> orders) {}

    @Operation(summary = "Admin: delayed orders and the reasons")
    @GetMapping("/delays")
    public DelaysResponse delays(@RequestParam(defaultValue = "24") @Min(1) @Max(168) int hours) {
        List<OrderReport> delayed = reports.delayedSince(Instant.now().minus(Duration.ofHours(hours)));
        Map<DelayReason, Long> counts = delayed.stream().collect(
                Collectors.groupingBy(r -> r.delays().getFirst().reason(), Collectors.counting()));
        return new DelaysResponse(counts, delayed);
    }
}
