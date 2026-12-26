package com.tomato.backend.config;

import com.tomato.backend.service.TrackingService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration
public class TrackingConfig {

    @Bean
    public RedisMessageListenerContainer trackingListener(RedisConnectionFactory redis, TrackingService tracking) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis);
        container.addMessageListener(tracking, new ChannelTopic(TrackingService.CHANNEL));
        // By default every message gets a new thread. Ours only wakes others, so none is needed.
        container.setTaskExecutor(new SyncTaskExecutor());
        container.setSubscriptionExecutor(new SimpleAsyncTaskExecutor("tracking-"));
        return container;
    }
}