package com.tomato.backend.service;

import com.tomato.backend.dto.NearbyRider;
import com.tomato.backend.dto.RiderPosition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// Rider positions live only in Redis, so pings never touch Postgres:
//   riders:geo   GEO set of online riders, for "who is near this point?"
//   riders:seen  rider id -> time of last ping, to find riders who went silent
//   rider:<id>   last known position, kept for a day so tracking can still show it
@Service
public class RiderLocationService {

    private static final String GEO = "riders:geo";
    private static final String SEEN = "riders:seen";
    private static final Duration KEEP_LAST_POSITION = Duration.ofDays(1);

    // A Lua script runs as one step, so nobody can see a half-written ping
    private static final RedisScript<Long> PING = RedisScript.of("""
            redis.call('GEOADD', KEYS[1], ARGV[3], ARGV[2], ARGV[1])
            redis.call('ZADD', KEYS[2], ARGV[4], ARGV[1])
            redis.call('HSET', KEYS[3], 'lat', ARGV[2], 'lng', ARGV[3], 'seen', ARGV[4])
            redis.call('EXPIRE', KEYS[3], ARGV[5])
            return 1
            """, Long.class);

    // First drops riders who went silent, then searches. So an offline rider is never returned.
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> NEARBY = RedisScript.of("""
            for _, id in ipairs(redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', ARGV[1])) do
                redis.call('ZREM', KEYS[1], id)
                redis.call('ZREM', KEYS[2], id)
            end
            local found = redis.call('GEOSEARCH', KEYS[1], 'FROMLONLAT', ARGV[3], ARGV[2],
                    'BYRADIUS', ARGV[4], 'm', 'ASC', 'COUNT', ARGV[5], 'WITHDIST')
            local flat = {}
            for _, rider in ipairs(found) do
                flat[#flat + 1] = rider[1]
                flat[#flat + 1] = rider[2]
            end
            return flat
            """, List.class);

    private final StringRedisTemplate redis;
    private final Duration offlineAfter;

    public RiderLocationService(StringRedisTemplate redis,
                                @Value("${app.riders.offline-after}") Duration offlineAfter) {
        this.redis = redis;
        this.offlineAfter = offlineAfter;
    }

    public RiderPosition ping(UUID riderId, double lat, double lng) {
        Instant now = Instant.ofEpochMilli(System.currentTimeMillis());
        redis.execute(PING, List.of(GEO, SEEN, key(riderId)),
                riderId.toString(), String.valueOf(lat), String.valueOf(lng),
                String.valueOf(now.toEpochMilli()), String.valueOf(KEEP_LAST_POSITION.toSeconds()));
        redis.convertAndSend(TrackingService.CHANNEL, riderId.toString()); // wakes customers who follow this rider
        return new RiderPosition(riderId, lat, lng, true, now);
    }

    // Empty if the rider has not sent a position in the last day
    public Optional<RiderPosition> find(UUID riderId) {
        List<String> values = redis.<String, String>opsForHash()
                .multiGet(key(riderId), List.of("lat", "lng", "seen"));
        if (values.contains(null)) {
            return Optional.empty();
        }
        Instant seen = Instant.ofEpochMilli(Long.parseLong(values.get(2)));
        return Optional.of(new RiderPosition(riderId, Double.parseDouble(values.get(0)),
                Double.parseDouble(values.get(1)), seen.isAfter(offlineCutoff()), seen));
    }

    // Online riders within the radius, nearest first
    public List<NearbyRider> nearby(double lat, double lng, double radiusMeters, int limit) {
        List<?> flat = redis.execute(NEARBY, List.of(GEO, SEEN),
                String.valueOf(offlineCutoff().toEpochMilli()), String.valueOf(lat), String.valueOf(lng),
                String.valueOf(radiusMeters), String.valueOf(limit));
        List<NearbyRider> riders = new ArrayList<>();
        for (int i = 0; i < flat.size(); i += 2) {
            riders.add(new NearbyRider(UUID.fromString((String) flat.get(i)),
                    Double.parseDouble((String) flat.get(i + 1))));
        }
        return riders;
    }

    private Instant offlineCutoff() {
        return Instant.now().minus(offlineAfter);
    }

    private static String key(UUID riderId) {
        return "rider:" + riderId;
    }
}
