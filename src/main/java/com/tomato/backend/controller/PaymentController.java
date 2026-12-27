package com.tomato.backend.controller;

import com.tomato.backend.dto.PaymentWebhookEvent;
import com.tomato.backend.exception.ApiException;
import com.tomato.backend.security.WebhookSigner;
import com.tomato.backend.service.PaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentService paymentService;
    private final WebhookSigner signer;
    private final ObjectMapper objectMapper;

    public PaymentController(PaymentService paymentService, WebhookSigner signer, ObjectMapper objectMapper) {
        this.paymentService = paymentService;
        this.signer = signer;
        this.objectMapper = objectMapper;
    }

    public record WebhookResponse(boolean received, PaymentService.Result result) {}

    // byte[] on purpose: the signature covers the exact bytes sent, so check them before parsing
    @Operation(summary = "Payment provider: report a payment. Header X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, t.body)>")
    @SecurityRequirements
    @PostMapping("/webhook")
    public WebhookResponse webhook(
            @RequestHeader(name = "X-Signature", required = false) String signature,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    mediaType = "application/json", schema = @Schema(implementation = PaymentWebhookEvent.class)))
            @RequestBody byte[] rawBody) {

        if (!signer.isValid(signature, rawBody)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE",
                    "Webhook signature is missing, wrong or expired");
        }
        PaymentWebhookEvent event;
        try {
            event = objectMapper.readValue(rawBody, PaymentWebhookEvent.class);
        } catch (JacksonException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EVENT", "Webhook body is not a valid event");
        }
        return new WebhookResponse(true, paymentService.handle(event));
    }
}
