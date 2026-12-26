package com.tomato.backend.service;

import com.tomato.backend.entity.*;
import com.tomato.backend.exception.ApiException;
import com.tomato.backend.repository.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

// Everything that happens to an offer after dispatch has made it
@Service
public class OfferService {

    private final OfferRepository offers;
    private final OrderRepository orders;
    private final RiderLoadRepository loads;
    private final DispatchJobRepository jobs;
    private final TransactionTemplate transaction;

    public OfferService(OfferRepository offers, OrderRepository orders, RiderLoadRepository loads,
                        DispatchJobRepository jobs, TransactionTemplate transaction) {
        this.offers = offers;
        this.orders = orders;
        this.loads = loads;
        this.jobs = jobs;
        this.transaction = transaction;
    }

    public List<Offer> open(UUID riderId) {
        return offers.findOpen(riderId, Instant.now());
    }

    // The rider's place was already reserved when the offer was made, so accepting never exceeds capacity
    @Transactional
    public Offer accept(UUID offerId, UUID riderId) {
        Order order = lockOrder(offerId, riderId);
        Offer offer = offers.findById(offerId).orElseThrow();
        if (offer.getStatus() == OfferStatus.ACCEPTED) {
            return offer; // a retry of the same accept is harmless
        }
        if (!offer.isOpen()) {
            throw closed();
        }
        offer.close(OfferStatus.ACCEPTED);
        order.setRiderId(riderId);
        return offer;
    }

    public Offer decline(UUID offerId, UUID riderId) {
        Offer declined = transaction.execute(status -> {
            lockOrder(offerId, riderId);
            Offer offer = offers.findById(offerId).orElseThrow();
            if (offer.getStatus() == OfferStatus.DECLINED) {
                return offer;
            }
            if (!offer.isOpen()) {
                throw closed();
            }
            offer.close(OfferStatus.DECLINED);
            loads.release(riderId);
            return offer;
        });
        // After the commit, holding no locks: look for the next rider now, not when the 30 s are over
        jobs.reschedule(declined.getOrderId(), Instant.now());
        return declined;
    }

    // Called inside the transaction that changes the order, which already holds the order lock
    public void orderReady(Order order) {
        jobs.enqueue(order.getId(), Instant.now());
    }

    public void orderDelivered(Order order) {
        loads.release(order.getRiderId());
    }

    public void orderCancelled(Order order) {
        if (order.getRiderId() != null) {
            loads.release(order.getRiderId());
            return;
        }
        offers.findByOrderIdAndStatus(order.getId(), OfferStatus.PENDING).ifPresent(offer -> {
            offer.close(OfferStatus.REVOKED);
            loads.release(offer.getRiderId());
        });
    }

    // Accept, decline, cancel and expiry all lock the order first, so exactly one of them wins
    private Order lockOrder(UUID offerId, UUID riderId) {
        UUID orderId = offers.findOrderId(offerId, riderId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", "Offer not found"));
        return orders.findForUpdate(orderId).orElseThrow();
    }

    private ApiException closed() {
        return new ApiException(HttpStatus.CONFLICT, "OFFER_CLOSED", "This offer is no longer open");
    }
}