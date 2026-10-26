package com.conmod.discord.service;

import com.conmod.discord.model.Message;
import com.conmod.discord.model.ModerationVerdict;

/**
 * Result DTO returned when posting a message through the moderation pipeline.
 */
public class MessagePostingResult {
    private final boolean success;
    private final boolean reviewPending;
    private final String reviewId;
    private final Message postedMessage;
    private final ModerationVerdict verdict;
    private final String alertMessage;

    public MessagePostingResult(boolean success, 
                                boolean reviewPending, 
                                String reviewId, 
                                Message postedMessage, 
                                ModerationVerdict verdict, 
                                String alertMessage) {
        this.success = success;
        this.reviewPending = reviewPending;
        this.reviewId = reviewId;
        this.postedMessage = postedMessage;
        this.verdict = verdict;
        this.alertMessage = alertMessage;
    }

    public static MessagePostingResult success(Message message, ModerationVerdict verdict) {
        return new MessagePostingResult(true, false, null, message, verdict, null);
    }

    public static MessagePostingResult reviewPending(String reviewId, Message message, ModerationVerdict verdict, String alertMessage) {
        return new MessagePostingResult(true, true, reviewId, message, verdict, alertMessage);
    }

    public static MessagePostingResult flagged(Message message, ModerationVerdict verdict) {
        return new MessagePostingResult(true, false, null, message, verdict, "Message flagged for moderator review: " + verdict.getViolationDetails());
    }

    public static MessagePostingResult blocked(ModerationVerdict verdict, String alertMessage) {
        return new MessagePostingResult(false, false, null, null, verdict, alertMessage);
    }

    public boolean isSuccess() {
        return success;
    }

    public boolean isReviewPending() {
        return reviewPending;
    }

    public String getReviewId() {
        return reviewId;
    }

    public Message getPostedMessage() {
        return postedMessage;
    }

    public ModerationVerdict getVerdict() {
        return verdict;
    }

    public String getAlertMessage() {
        return alertMessage;
    }

    public String toJson() {
        return "{" +
                "\"success\":" + success + "," +
                "\"reviewPending\":" + reviewPending + "," +
                "\"reviewId\":" + (reviewId != null ? "\"" + escape(reviewId) + "\"" : "null") + "," +
                "\"alertMessage\":" + (alertMessage != null ? "\"" + escape(alertMessage) + "\"" : "null") + "," +
                "\"message\":" + (postedMessage != null ? postedMessage.toJson() : "null") + "," +
                "\"verdict\":" + (verdict != null ? verdict.toJson() : "null") +
                "}";
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }
}
