package com.tomato.backend.repository;

import com.tomato.backend.entity.RiderLoad;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

public interface RiderLoadRepository extends JpaRepository<RiderLoad, UUID> {

    @Query("select r.riderId from RiderLoad r where r.riderId in :riderIds and r.activeOrders >= r.capacity")
    Set<UUID> findFull(Collection<UUID> riderIds);

    @Modifying
    @Query(nativeQuery = true, value = """
            insert into rider_loads (rider_id, capacity, active_orders) values (:riderId, :capacity, 0)
            """)
    void create(UUID riderId, int capacity);

    // Checks and takes one place in a single statement. Returns 0 if the rider is full.
    @Modifying
    @Query(nativeQuery = true, value = """
            insert into rider_loads (rider_id, capacity, active_orders)
            values (:riderId, :defaultCapacity, 1)
            on conflict (rider_id) do update set active_orders = rider_loads.active_orders + 1
            where rider_loads.active_orders < rider_loads.capacity
            """)
    int reserve(UUID riderId, int defaultCapacity);

    @Modifying
    @Query(nativeQuery = true, value = """
            update rider_loads set active_orders = active_orders - 1
            where rider_id = :riderId and active_orders > 0
            """)
    int release(UUID riderId);
}
