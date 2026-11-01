package com.conmod.chat.model;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Represents a Chat application message with content, attachments, and moderation state.
 */
public class Message {
    private final String id;
    private final String channelId;
    private final User author;
    private final String content;
    private final ContentAttachment attachment;
    private final long timestamp;
    private final ModerationVerdict verdict;
    private final MessageStatus status;
    private final boolean isSystem;

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("hh:mm a").withZone(ZoneId.systemDefault());

    public Message(String id, 
                   String channelId, 
                   User author, 
                   String content, 
                   ContentAttachment attachment, 
                   long timestamp, 
                   ModerationVerdict verdict, 
                   MessageStatus status, 
                   boolean isSystem) {
        this.id = id;
        this.channelId = channelId;
        this.author = author;
        this.content = content != null ? content : "";
        this.attachment = attachment;
        this.timestamp = timestamp > 0 ? timestamp : System.currentTimeMillis();
        this.verdict = verdict;
        this.status = status != null ? status : MessageStatus.POSTED;
        this.isSystem = isSystem;
    }

    public static Message createSystemAlert(String channelId, User botUser, String text) {
        return new Message(
            "sys-" + System.currentTimeMillis() + "-" + (int)(Math.random()*1000),
            channelId,
            botUser,
            text,
            null,
            System.currentTimeMillis(),
            null,
            MessageStatus.POSTED,
            true
        );
    }

    public String getId() {
        return id;
    }

    public String getChannelId() {
        return channelId;
    }

    public User getAuthor() {
        return author;
    }

    public String getContent() {
        return content;
    }

    public ContentAttachment getAttachment() {
        return attachment;
    }

    public boolean hasAttachment() {
        return attachment != null;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public String getFormattedTime() {
        return TIME_FORMATTER.format(Instant.ofEpochMilli(timestamp));
    }

    public ModerationVerdict getVerdict() {
        return verdict;
    }

    public MessageStatus getStatus() {
        return status;
    }

    public boolean isFlagged() {
        return status == MessageStatus.FLAGGED_REVIEW;
    }

    public boolean isBlocked() {
        return status == MessageStatus.BLOCKED;
    }

    public boolean isSystem() {
        return isSystem;
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"id\":\"").append(escape(id)).append("\",");
        sb.append("\"channelId\":\"").append(escape(channelId)).append("\",");
        sb.append("\"content\":\"").append(escape(content)).append("\",");
        sb.append("\"timestamp\":").append(timestamp).append(",");
        sb.append("\"formattedTime\":\"").append(getFormattedTime()).append("\",");
        sb.append("\"status\":\"").append(status.name()).append("\",");
        sb.append("\"isFlagged\":").append(isFlagged()).append(",");
        sb.append("\"isBlocked\":").append(isBlocked()).append(",");
        sb.append("\"isSystem\":").append(isSystem).append(",");
        
        sb.append("\"author\":").append(author != null ? author.toJson() : "null").append(",");
        sb.append("\"attachment\":").append(attachment != null ? attachment.toJson() : "null").append(",");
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
