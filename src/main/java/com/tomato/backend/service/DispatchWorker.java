package com.tomato.backend.service;

import com.tomato.backend.repository.DispatchJobRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

// Background threads that empty the dispatch queue, separate from HTTP requests
@Component
public class DispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);
    private static final long IDLE_MS = 200;
    private static final long ERROR_MS = 2000;

    private final DispatchService dispatch;
    private final DispatchJobRepository jobs;
    private final int workers;
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private volatile boolean running = true;

    public DispatchWorker(DispatchService dispatch, DispatchJobRepository jobs,
                          @Value("${app.dispatch.workers}") int workers) {
        this.dispatch = dispatch;
        this.jobs = jobs;
        this.workers = workers;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        jobs.enqueueMissing(Instant.now());
        for (int i = 0; i < workers; i++) {
            threads.submit(this::loop);
        }
    }

    private void loop() {
        while (running) {
            long pause = 0;
            try {
                if (!dispatch.dispatchNext()) {
                    pause = IDLE_MS;
                }
            } catch (RuntimeException e) {
                log.error("Dispatch worker failed, retrying", e);
                pause = ERROR_MS;
            }
            try {
                Thread.sleep(pause);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    @PreDestroy
    public void stop() throws InterruptedException {
        running = false;
        threads.shutdown();
        threads.awaitTermination(5, TimeUnit.SECONDS);
    }
}