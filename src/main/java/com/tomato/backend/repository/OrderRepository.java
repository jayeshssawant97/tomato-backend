package com.tomato.backend.repository;

import com.tomato.backend.dto.TrackedOrder;
import com.tomato.backend.entity.Order;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    Optional<Order> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);

    // SELECT ... FOR UPDATE: parallel changes to one order wait for each other
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findForUpdate(UUID id);

    @Query("""
            select new com.tomato.backend.dto.TrackedOrder(
                o.id, o.status, o.riderId, o.acceptedAt, r.lat, r.lng, o.dropLat, o.dropLng)
            from Order o join Restaurant r on r.id = o.restaurantId
            where o.id = :id
            """)
    Optional<TrackedOrder> findTracked(UUID id);

    // Works for customers, restaurants and riders, because every user id is unique
    @Query("""
            select o from Order o
            where o.customerId = :userId or o.restaurantId = :userId or o.riderId = :userId
            order by o.placedAt desc
            """)
    List<Order> findRecentOf(UUID userId, Limit limit);

    List<Order> findByPlacedAtAfterOrderByPlacedAtDesc(Instant since, Limit limit);
}
