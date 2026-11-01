package com.conmod.chat.model;

/**
 * Lifecycle status of a Chat message after moderation.
 */
public enum MessageStatus {
    POSTED("Clean"),
    FLAGGED_REVIEW("Flagged for Review"),
    PENDING_REVIEW("Pending Moderator Review"),
    APPROVED("Approved by Moderator"),
    REJECTED("Rejected by Moderator"),
    BLOCKED("Blocked by AutoMod");

    private final String label;

    MessageStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
