package com.tomato.backend.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.List;
import java.util.UUID;

public record CreateOrderRequest(
        @NotNull UUID restaurantId,
        @NotEmpty @Size(max = 50) List<@NotNull @Valid Item> items,
        @NotNull @Valid Location dropoff) {

    public record Item(
            @NotNull UUID menuItemId,
            @NotNull @Min(1) @Max(50) Integer quantity) {}
}