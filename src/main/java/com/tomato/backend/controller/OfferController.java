package com.tomato.backend.controller;

import com.tomato.backend.entity.Offer;
import com.tomato.backend.entity.OfferStatus;
import com.tomato.backend.service.OfferService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/riders/{riderId}/offers")
@PreAuthorize("hasRole('RIDER') and #riderId == principal.id()")
public class OfferController {

    private final OfferService offerService;

    public OfferController(OfferService offerService) {
        this.offerService = offerService;
    }

    public record OpenOffer(UUID offerId, UUID orderId) {}
    public record OffersResponse(List<OpenOffer> offers) {}
    public record OfferResult(UUID offerId, UUID orderId, OfferStatus status) {}

    @Operation(summary = "Rider: my open offers")
    @GetMapping
    public OffersResponse open(@PathVariable UUID riderId) {
        return new OffersResponse(offerService.open(riderId).stream()
                .map(o -> new OpenOffer(o.getId(), o.getOrderId())).toList());
    }

    @Operation(summary = "Rider: accept an offer within 30 seconds")
    @PostMapping("/{offerId}/accept")
    public OfferResult accept(@PathVariable UUID riderId, @PathVariable UUID offerId) {
        return result(offerService.accept(offerId, riderId));
    }

    @Operation(summary = "Rider: decline an offer, so the next rider gets it")
    @PostMapping("/{offerId}/decline")
    public OfferResult decline(@PathVariable UUID riderId, @PathVariable UUID offerId) {
        return result(offerService.decline(offerId, riderId));
    }

    private OfferResult result(Offer offer) {
        return new OfferResult(offer.getId(), offer.getOrderId(), offer.getStatus());
    }
}
