package com.tomato.backend.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

// Latitude stops at 85 because Redis GEO cannot store positions closer to the poles
public record Location(
        @NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {}