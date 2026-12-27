package com.tomato.backend.controller;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomato.backend.dto.SupportAnswer;
import com.tomato.backend.security.AuthUser;
import com.tomato.backend.service.SupportService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/support")
public class SupportController {

    private final SupportService supportService;

    public SupportController(SupportService supportService) {
        this.supportService = supportService;
    }

    // orderId is optional: without it, we answer about the user's newest open order
    public record AskRequest(
            @NotBlank @Size(max = 1000) @JsonAlias({"message", "query", "text"}) String question,
            @JsonAlias("orderId") UUID orderId) {}

    @Operation(summary = "Ask about an order, for example \"where is my order?\" or \"why is it late?\"")
    @PostMapping("/ask")
    public SupportAnswer ask(@Valid @RequestBody AskRequest request, @AuthenticationPrincipal AuthUser user) {
        return supportService.ask(request.question(), request.orderId(), user);
    }
}
