package com.conmod.chat.model;

/**
 * Types of Chat channels available in the ConMod server.
 */
public enum ChannelType {
    TEXT("Text Channel"),
    ANNOUNCEMENT("Announcement"),
    AUDIT_LOGS("Moderation Audit Logs");

    private final String description;

    ChannelType(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }
}
