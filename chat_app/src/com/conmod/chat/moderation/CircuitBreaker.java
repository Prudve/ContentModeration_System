package com.conmod.chat.moderation;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Circuit Breaker Pattern for the Moderation Inference Gateway.
 * Protects the system against cascading network failures, timeouts, and inference outages.
 *
 * States:
 *   - CLOSED: Normal operation. Requests flow to Python inference.
 *   - OPEN: Inference service is failing or timed out. Calls bypass network and execute local fallback.
 *   - HALF_OPEN: Trial period after reset timeout to check if Python inference has recovered.
 */
public class CircuitBreaker {

    public enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    private final String name;
    private final int failureThreshold;
    private final long resetTimeoutMs;
    private final AtomicReference<State> state = new AtomicReference<>(State.CLOSED);
    private final AtomicInteger failureCount = new AtomicInteger(0);
    private final AtomicInteger successCount = new AtomicInteger(0);
    private final AtomicLong lastStateChangeTime = new AtomicLong(System.currentTimeMillis());

    public CircuitBreaker(String name, int failureThreshold, long resetTimeoutMs) {
        this.name = name != null ? name : "InferenceCircuitBreaker";
        this.failureThreshold = Math.max(1, failureThreshold);
        this.resetTimeoutMs = Math.max(1000L, resetTimeoutMs);
    }

    public CircuitBreaker() {
        this("PythonInferenceBreaker", 3, 10_000L); // 3 consecutive failures trips for 10 seconds
    }

    public State getState() {
        checkHealthTransition();
        return state.get();
    }

    public boolean isCallPermitted() {
        checkHealthTransition();
        return state.get() != State.OPEN;
    }

    private void checkHealthTransition() {
        if (state.get() == State.OPEN) {
            long now = System.currentTimeMillis();
            if (now - lastStateChangeTime.get() >= resetTimeoutMs) {
                if (state.compareAndSet(State.OPEN, State.HALF_OPEN)) {
                    lastStateChangeTime.set(now);
                    successCount.set(0);
                    System.out.println("[CircuitBreaker] " + name + " transition -> HALF_OPEN (probing inference)");
                }
            }
        }
    }

    public void recordSuccess() {
        failureCount.set(0);
        if (state.get() == State.HALF_OPEN) {
            if (successCount.incrementAndGet() >= 2) {
                state.set(State.CLOSED);
                lastStateChangeTime.set(System.currentTimeMillis());
                System.out.println("[CircuitBreaker] " + name + " transition -> CLOSED (inference recovered)");
            }
        }
    }

    public void recordFailure(Throwable throwable) {
        lastStateChangeTime.set(System.currentTimeMillis());
        int fails = failureCount.incrementAndGet();
        if (state.get() == State.HALF_OPEN || fails >= failureThreshold) {
            state.set(State.OPEN);
            System.err.println("[CircuitBreaker] " + name + " transition -> OPEN (tripped by: " 
                    + (throwable != null ? throwable.getMessage() : "failure") + ")");
        }
    }

    /**
     * Executes the protected supplier through the circuit breaker, failing over to fallback on failure.
     */
    public <T> T executeWithFallback(Supplier<T> primary, Supplier<T> fallback) {
        if (!isCallPermitted()) {
            return fallback.get();
        }
        try {
            T result = primary.get();
            recordSuccess();
            return result;
        } catch (Throwable t) {
            recordFailure(t);
            return fallback.get();
        }
    }

    public String getName() { return name; }
    public int getFailureCount() { return failureCount.get(); }
}
