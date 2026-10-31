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

    // ---------------------------------------------------------------------
    // [Krishna - U4/U11 visibility changes] Used by messaging.DecisionEnforcer
    // to apply a moderator's final decision to an already delivered message.
    // ---------------------------------------------------------------------

    /** Finds a visible message by id, or null. */
    public Message findMessage(String messageId) {
        if (messageId == null) return null;
        synchronized (messages) {
            for (Message m : messages) {
                if (messageId.equals(m.getId())) return m;
            }
        }
        return null;
    }

    /** Removes a visible message (moderator removal). Returns the removed message or null. */
    public Message removeMessage(String messageId) {
        if (messageId == null) return null;
        synchronized (messages) {
            Iterator<Message> it = messages.iterator();
            while (it.hasNext()) {
                Message m = it.next();
                if (messageId.equals(m.getId())) {
                    it.remove();
                    return m;
                }
            }
        }
        return null;
    }

    /**
     * Puts a message back in chronological position (restored after an overturned appeal).
     * Does nothing if a message with the same id is already visible.
     */
    public void restoreMessage(Message message) {
        if (message == null) return;
        synchronized (messages) {
            if (findMessage(message.getId()) != null) return;
            int idx = messages.size();
            while (idx > 0 && messages.get(idx - 1).getTimestamp() > message.getTimestamp()) idx--;
            messages.add(idx, message);
            if (messages.size() > MAX_MESSAGES) {
                messages.remove(0);
            }
        }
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
