package com.tomato.backend.repository;

import com.tomato.backend.entity.PaymentEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public interface PaymentEventRepository extends JpaRepository<PaymentEvent, String> {

    // Returns 1 for a new event, 0 for a duplicate. Parallel duplicates wait for the first one.
    @Modifying
    @Query(nativeQuery = true, value = """
            insert into payment_events (id, order_id, amount, received_at)
            values (:id, :orderId, :amount, :receivedAt)
            on conflict (id) do nothing
            """)
    int insertIfNew(String id, UUID orderId, BigDecimal amount, Instant receivedAt);
}