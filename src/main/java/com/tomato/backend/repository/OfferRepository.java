package com.tomato.backend.repository;

import com.tomato.backend.entity.Offer;
import com.tomato.backend.entity.OfferStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface OfferRepository extends JpaRepository<Offer, UUID> {

    Optional<Offer> findByOrderIdAndStatus(UUID orderId, OfferStatus status);

    List<Offer> findByOrderIdIn(Collection<UUID> orderIds);

    @Query("select o.orderId from Offer o where o.id = :offerId and o.riderId = :riderId")
    Optional<UUID> findOrderId(UUID offerId, UUID riderId);

    @Query("""
            select o from Offer o
            where o.riderId = :riderId and o.status = OfferStatus.PENDING and o.expiresAt > :now
            order by o.createdAt
            """)
    List<Offer> findOpen(UUID riderId, Instant now);

    // Riders who recently let this order pass
    @Query("select o.riderId from Offer o where o.orderId = :orderId and o.closedAt > :since")
    Set<UUID> findRefusedSince(UUID orderId, Instant since);
}
