package com.conmod.chat.moderation;

import com.conmod.chat.moderation.ModerationRule.RuleResult;
import com.conmod.chat.moderation.ScoreAggregator.ModerationDecision;
import com.conmod.chat.util.WebHelpers.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Observer Pattern for Content Moderation Events.
 * Allows decoupling of logging, auditing, and retraining feedback collection from the core gateway.
 */
public interface ModerationObserver {

    void onModerationEvent(ModerationEvent event);

    // =========================================================================
    // Moderation Event
    // =========================================================================
    public static class ModerationEvent {
        private final Content content;
        private final List<RuleResult> ruleResults;
        private final ModerationDecision finalDecision;
        private final long latencyMs;
        private final CircuitBreaker.State circuitState;
        private final long timestamp;

        public ModerationEvent(Content content, List<RuleResult> ruleResults, ModerationDecision finalDecision,
                               long latencyMs, CircuitBreaker.State circuitState) {
            this.content = content;
            this.ruleResults = ruleResults != null ? List.copyOf(ruleResults) : Collections.emptyList();
            this.finalDecision = finalDecision;
            this.latencyMs = latencyMs;
            this.circuitState = circuitState;
            this.timestamp = System.currentTimeMillis();
        }

        public Content getContent() { return content; }
        public List<RuleResult> getRuleResults() { return ruleResults; }
        public ModerationDecision getFinalDecision() { return finalDecision; }
        public long getLatencyMs() { return latencyMs; }
        public CircuitBreaker.State getCircuitState() { return circuitState; }
        public long getTimestamp() { return timestamp; }
    }

    // =========================================================================
    // Observable Subject
    // =========================================================================
    public static class ModerationEventSubject {
        private final List<ModerationObserver> observers = new CopyOnWriteArrayList<>();

        public void registerObserver(ModerationObserver observer) {
            if (observer != null && !observers.contains(observer)) {
                observers.add(observer);
            }
        }

        public void unregisterObserver(ModerationObserver observer) {
            if (observer != null) {
                observers.remove(observer);
            }
        }

        public void notifyObservers(ModerationEvent event) {
            for (ModerationObserver observer : observers) {
                try {
                    observer.onModerationEvent(event);
                } catch (Exception e) {
                    System.err.println("[ModerationEventSubject] Observer error: " + e.getMessage());
                }
            }
        }
    }

    // =========================================================================
    // Retraining Feedback Log Observer (Appends JSONL for ML Retraining)
    // =========================================================================
    public static class FeedbackLogObserver implements ModerationObserver {
        private final Path feedbackJsonlPath;

        public FeedbackLogObserver(Path feedbackJsonlPath) {
            this.feedbackJsonlPath = feedbackJsonlPath;
            if (feedbackJsonlPath != null && feedbackJsonlPath.getParent() != null) {
                try {
                    Files.createDirectories(feedbackJsonlPath.getParent());
                } catch (IOException ignored) {}
            }
        }

        @Override
        public void onModerationEvent(ModerationEvent event) {
            if (feedbackJsonlPath == null) return;
            try {
                String line = Json.obj()
                        .put("timestamp", Instant.ofEpochMilli(event.getTimestamp()).toString())
                        .put("content_id", event.getContent().getId())
                        .put("author", event.getContent().getAuthor())
                        .put("content_type", event.getContent().getContentType().name())
                        .put("text", event.getContent().getSearchableText())
                        .put("decision", event.getFinalDecision().name())
                        .put("circuit_breaker", event.getCircuitState().name())
                        .put("latency_ms", event.getLatencyMs())
                        .toJson() + "\n";

                Files.writeString(
                        feedbackJsonlPath,
                        line,
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND
                );
            } catch (IOException e) {
                System.err.println("[FeedbackLogObserver] Failed to append feedback JSONL: " + e.getMessage());
            }
        }
    }
}
