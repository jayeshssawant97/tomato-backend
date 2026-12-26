package com.tomato.backend.repository;

import com.tomato.backend.entity.DispatchJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface DispatchJobRepository extends JpaRepository<DispatchJob, UUID> {

    // SKIP LOCKED: each worker takes a different job, and nobody waits
    @Query(nativeQuery = true, value = """
            select order_id from dispatch_jobs where run_at <= :now
            order by run_at limit 1 for update skip locked
            """)
    Optional<UUID> claimDue(Instant now);

    @Modifying
    @Query(nativeQuery = true, value = """
            insert into dispatch_jobs (order_id, run_at) values (:orderId, :runAt)
            on conflict (order_id) do nothing
            """)
    int enqueue(UUID orderId, Instant runAt);

    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = "update dispatch_jobs set run_at = :runAt where order_id = :orderId")
    int reschedule(UUID orderId, Instant runAt);

    @Modifying
    @Query(nativeQuery = true, value = "delete from dispatch_jobs where order_id = :orderId")
    int finish(UUID orderId);

    // Orders that became READY before this queue existed
    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = """
            insert into dispatch_jobs (order_id, run_at)
            select id, :runAt from orders where status = 'READY' and rider_id is null
            on conflict (order_id) do nothing
            """)
    int enqueueMissing(Instant runAt);
}