
package com.tomato.backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class HealthController {

    @Operation(summary = "Is the app running?")
    @SecurityRequirements
    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of(
                "application", "Tomato Backend",
                "status", "RUNNING"
        );
    }
}

