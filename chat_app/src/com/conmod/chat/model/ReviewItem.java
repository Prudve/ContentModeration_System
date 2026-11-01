package com.conmod.chat.model;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Represents an item in the Moderator Review Queue awaiting human review by an admin
 * via the JavaFX Desktop Application or Dashboard.
 */
public class ReviewItem {
    private final String id;
    private final Message message;
    private final String channelId;
    private final String channelName;
    private final ModerationVerdict verdict;
    private final long submittedAt;
    private String status; // "PENDING", "APPROVED", "REJECTED"
    private long reviewedAt;
    private String reviewedBy;
    private String reviewNote;

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    public ReviewItem(String id, Message message, String channelId, String channelName, ModerationVerdict verdict) {
        this.id = id;
        this.message = message;
        this.channelId = channelId;
        this.channelName = channelName;
        this.verdict = verdict;
        this.submittedAt = System.currentTimeMillis();
        this.status = "PENDING";
        this.reviewedAt = 0;
        this.reviewedBy = null;
        this.reviewNote = null;
    }

    public String getId() {
        return id;
    }

    public Message getMessage() {
        return message;
    }

    public String getChannelId() {
        return channelId;
    }

    public String getChannelName() {
        return channelName;
    }

    public ModerationVerdict getVerdict() {
        return verdict;
    }

    public long getSubmittedAt() {
        return submittedAt;
    }

    public String getFormattedSubmittedAt() {
        return TIME_FORMATTER.format(Instant.ofEpochMilli(submittedAt));
    }

    public String getStatus() {
        return status;
    }

    public boolean isPending() {
        return "PENDING".equalsIgnoreCase(status);
    }

    public boolean isApproved() {
        return "APPROVED".equalsIgnoreCase(status);
    }

    public boolean isRejected() {
        return "REJECTED".equalsIgnoreCase(status);
    }

    public void approve(String moderator, String note) {
        this.status = "APPROVED";
        this.reviewedAt = System.currentTimeMillis();
        this.reviewedBy = moderator != null ? moderator : "Admin";
        this.reviewNote = note != null ? note : "Approved by moderator";
    }

    public void reject(String moderator, String note) {
        this.status = "REJECTED";
        this.reviewedAt = System.currentTimeMillis();
        this.reviewedBy = moderator != null ? moderator : "Admin";
        this.reviewNote = note != null ? note : "Rejected by moderator violation";
    }

    public long getReviewedAt() {
        return reviewedAt;
    }

    public String getReviewedBy() {
        return reviewedBy;
    }

    public String getReviewNote() {
        return reviewNote;
    }

    public List<String> getInfluentialTokens() {
        List<String> tokens = new ArrayList<>();
        if (verdict != null && verdict.getReasons() != null) {
            for (String r : verdict.getReasons()) {
                if (r != null && !r.isBlank()) {
                    String clean = r.contains(":") ? r.split(":", 2)[1] : r;
                    if (!tokens.contains(clean)) tokens.add(clean);
                }
            }
        }
        if (tokens.size() < 3 && message != null && message.getContent() != null) {
            for (String w : message.getContent().split("\\s+")) {
                String cleanWord = w.replaceAll("[^a-zA-Z0-9]", "");
                if (cleanWord.length() > 3 && !tokens.contains(cleanWord)) {
                    tokens.add(cleanWord);
                    if (tokens.size() >= 3) break;
                }
            }
        }
        return tokens.subList(0, Math.min(3, tokens.size()));
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"id\":\"").append(escape(id)).append("\",");
        sb.append("\"channelId\":\"").append(escape(channelId)).append("\",");
        sb.append("\"channelName\":\"").append(escape(channelName)).append("\",");
        sb.append("\"submittedAt\":").append(submittedAt).append(",");
        sb.append("\"formattedSubmittedAt\":\"").append(getFormattedSubmittedAt()).append("\",");
        sb.append("\"status\":\"").append(status).append("\",");
        sb.append("\"reviewedAt\":").append(reviewedAt).append(",");
        sb.append("\"reviewedBy\":").append(reviewedBy != null ? "\"" + escape(reviewedBy) + "\"" : "null").append(",");
        sb.append("\"reviewNote\":").append(reviewNote != null ? "\"" + escape(reviewNote) + "\"" : "null").append(",");
        sb.append("\"influentialTokens\":[");
        List<String> tokens = getInfluentialTokens();
        for (int i = 0; i < tokens.size(); i++) {
            sb.append("\"").append(escape(tokens.get(i))).append("\"");
            if (i < tokens.size() - 1) sb.append(",");
        }
        sb.append("],");
        sb.append("\"message\":").append(message != null ? message.toJson() : "null").append(",");
        sb.append("\"verdict\":").append(verdict != null ? verdict.toJson() : "null");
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
