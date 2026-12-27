package com.tomato.backend.config;

import io.swagger.v3.core.jackson.ModelResolver;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.PropertyNamingStrategies;

// Page: /docs. Machine-readable version: /openapi.json
@Configuration
public class OpenApiConfig {

    private static final String DESCRIPTION = """
            Food delivery backend: orders, payments, rider dispatch, live tracking and support.

            **Log in** with `POST /api/auth/login`, then send `Authorization: Bearer <token>`.

            **An order's life:** PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED, or CANCELLED before pickup.

            1. Customer: `POST /api/orders` with an `Idempotency-Key` header.
            2. Payment provider: `POST /api/payments/webhook`. The order becomes ACCEPTED.
            3. Restaurant: status READY. The nearest free rider gets an offer for 30 seconds.
            4. Rider: accept the offer, then status PICKED_UP and DELIVERED.
            5. Customer: follow it live on `GET /api/orders/{id}/track` (Server-Sent Events).

            **Errors** always look like `{"error": {"code": "...", "message": "...", "details": []}}`.
            """;

    @Bean
    public OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info().title("Tomato API").version("1.0").description(DESCRIPTION))
                .components(new Components().addSecuritySchemes("bearer", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }

    // The docs library does not know our snake_case setting, so tell it separately
    @Bean
    public ModelResolver modelResolver() {
        return new ModelResolver(Json.mapper().rebuild()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build());
    }
}
