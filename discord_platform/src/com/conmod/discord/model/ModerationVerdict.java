package com.conmod.discord.model;

import java.util.*;

/**
 * Encapsulates the complete moderation evaluation outcome for a message.
 */
public class ModerationVerdict {
    private final EvaluationStatus status;
    private final Map<ModerationCategory, Double> scores;
    private final List<String> reasons;
    private final long latencyMs;
    private final String evaluatedTier;
    private final String violationDetails;
    private final boolean fallback;

    public ModerationVerdict(EvaluationStatus status, 
                             Map<ModerationCategory, Double> scores, 
                             List<String> reasons, 
                             long latencyMs, 
                             String evaluatedTier, 
                             String violationDetails,
                             boolean fallback) {
        this.status = status;
        this.scores = scores != null ? Collections.unmodifiableMap(new LinkedHashMap<>(scores)) : Collections.emptyMap();
        this.reasons = reasons != null ? Collections.unmodifiableList(new ArrayList<>(reasons)) : Collections.emptyList();
        this.latencyMs = latencyMs;
        this.evaluatedTier = evaluatedTier != null ? evaluatedTier : "clean";
        this.violationDetails = violationDetails != null ? violationDetails : "";
        this.fallback = fallback;
    }

    public static ModerationVerdict clean(long latencyMs) {
        Map<ModerationCategory, Double> cleanScores = new LinkedHashMap<>();
        for (ModerationCategory cat : ModerationCategory.values()) {
            cleanScores.put(cat, 0.01);
        }
        return new ModerationVerdict(EvaluationStatus.ACCEPT, cleanScores, Collections.emptyList(), latencyMs, "clean", "Message is clean", false);
    }

    public static ModerationVerdict imageOnlyBypass() {
        return new ModerationVerdict(EvaluationStatus.ACCEPT, Collections.emptyMap(), Collections.emptyList(), 0, "image_unmoderated", "Image passed through (unmoderated model policy)", false);
    }

    public EvaluationStatus getStatus() {
        return status;
    }

    public boolean isBlocked() {
        return status == EvaluationStatus.REJECT;
    }

    public boolean isReview() {
        return status == EvaluationStatus.REVIEW;
    }

    public boolean isAccept() {
        return status == EvaluationStatus.ACCEPT;
    }

    public Map<ModerationCategory, Double> getScores() {
        return scores;
    }

    public List<String> getReasons() {
        return reasons;
    }

    public long getLatencyMs() {
        return latencyMs;
    }

    public String getEvaluatedTier() {
        return evaluatedTier;
    }

    public String getViolationDetails() {
        return violationDetails;
    }

    public boolean isFallback() {
        return fallback;
    }

    public String getFormattedSummary() {
        if (isAccept()) {
            return "Clean (All categories below 0.50 threshold)";
        }
        StringBuilder sb = new StringBuilder();
        if (isBlocked()) {
            sb.append("REJECTED [Block]: ");
        } else {
            sb.append("FLAGGED [Review]: ");
        }
        sb.append(violationDetails);
        return sb.toString();
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"status\":\"").append(status.name()).append("\",");
        sb.append("\"displayName\":\"").append(status.getDisplayName()).append("\",");
        sb.append("\"isBlocked\":").append(isBlocked()).append(",");
        sb.append("\"isReview\":").append(isReview()).append(",");
        sb.append("\"isAccept\":").append(isAccept()).append(",");
        sb.append("\"latencyMs\":").append(latencyMs).append(",");
        sb.append("\"tier\":\"").append(escape(evaluatedTier)).append("\",");
        sb.append("\"violationDetails\":\"").append(escape(violationDetails)).append("\",");
        sb.append("\"fallback\":").append(fallback).append(",");
        
        sb.append("\"scores\":{");
        int count = 0;
        for (Map.Entry<ModerationCategory, Double> entry : scores.entrySet()) {
            if (count++ > 0) sb.append(",");
            sb.append("\"").append(entry.getKey().getKey()).append("\":").append(entry.getValue());
        }
        sb.append("},");

        sb.append("\"reasons\":[");
        for (int i = 0; i < reasons.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append("\"").append(escape(reasons.get(i))).append("\"");
        }
        sb.append("]");

        sb.append("}");
        return sb.toString();
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }
}
