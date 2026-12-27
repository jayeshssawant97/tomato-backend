package com.tomato.backend.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

// For hosts like Vercel that pause the app between requests, so background workers cannot run.
// There the requests themselves empty the dispatch queue. Riders ping every 5 seconds, so whenever
// somebody could take an order, there are requests. Off by default: DispatchWorker does the work.
@Component
public class RequestDispatcher {

    private static final Logger log = LoggerFactory.getLogger(RequestDispatcher.class);
    private static final int MAX_JOBS = 20; // keeps one request from working for everybody
    private static final long PAUSE_MS = 200;

    private final DispatchService dispatch;
    private final boolean enabled;
    private final AtomicLong lastRun = new AtomicLong();

    public RequestDispatcher(DispatchService dispatch, @Value("${app.dispatch.in-requests}") boolean enabled) {
        this.dispatch = dispatch;
        this.enabled = enabled;
    }

    // After something changed that dispatch should react to at once
    public void runNow() {
        if (!enabled) {
            return;
        }
        lastRun.set(System.currentTimeMillis());
        try {
            for (int i = 0; i < MAX_JOBS && dispatch.dispatchNext(); i++) { }
        } catch (RuntimeException e) {
            // The job is still in the queue, and the user's own request has already succeeded
            log.warn("Dispatch inside a request failed: {}", e.getMessage());
        }
    }

    // On frequent requests: at most five times a second
    public void runSometimes() {
        long last = lastRun.get();
        long now = System.currentTimeMillis();
        if (enabled && now - last >= PAUSE_MS && lastRun.compareAndSet(last, now)) {
            runNow();
        }
    }
}
