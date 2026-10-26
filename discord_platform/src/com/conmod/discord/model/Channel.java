package com.conmod.discord.model;

import java.util.*;

/**
 * Represents a Discord Channel containing messages and metadata.
 */
public class Channel {
    private final String id;
    private final String name;
    private final String topic;
    private final ChannelType type;
    private final List<Message> messages;
    private static final int MAX_MESSAGES = 200;

    public Channel(String id, String name, String topic, ChannelType type) {
        this.id = id;
        this.name = name;
        this.topic = topic != null ? topic : "";
        this.type = type != null ? type : ChannelType.TEXT;
        this.messages = Collections.synchronizedList(new ArrayList<>());
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getTopic() {
        return topic;
    }

    public ChannelType getType() {
        return type;
    }

    public void addMessage(Message message) {
        synchronized (messages) {
            messages.add(message);
            if (messages.size() > MAX_MESSAGES) {
                messages.remove(0);
            }
        }
    }

    public List<Message> getRecentMessages(int limit) {
        synchronized (messages) {
            int size = messages.size();
            int start = Math.max(0, size - limit);
            return new ArrayList<>(messages.subList(start, size));
        }
    }

    public int getMessageCount() {
        return messages.size();
    }

    public String toJson() {
        return "{" +
                "\"id\":\"" + escape(id) + "\"," +
                "\"name\":\"" + escape(name) + "\"," +
                "\"topic\":\"" + escape(topic) + "\"," +
                "\"type\":\"" + type.name() + "\"," +
                "\"messageCount\":" + getMessageCount() +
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
