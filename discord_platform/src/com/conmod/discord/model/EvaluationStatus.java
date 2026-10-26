package com.conmod.discord.model;

/**
 * Moderation decision status according to ConMod policy.
 */
public enum EvaluationStatus {
    ACCEPT("Accept"),
    REVIEW("Moderator Review"),
    REJECT("Reject (Block)");

    private final String displayName;

    EvaluationStatus(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
