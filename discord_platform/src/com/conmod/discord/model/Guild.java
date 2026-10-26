package com.conmod.discord.model;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Represents a Discord Guild (Server).
 */
public class Guild {
    private final String id;
    private final String name;
    private final String icon;
    private final Map<String, Channel> channels;
    private final Map<String, User> members;

    public Guild(String id, String name, String icon) {
        this.id = id;
        this.name = name;
        this.icon = icon;
        this.channels = new LinkedHashMap<>();
        this.members = new ConcurrentHashMap<>();
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getIcon() {
        return icon;
    }

    public void addChannel(Channel channel) {
        channels.put(channel.getId(), channel);
    }

    public Channel getChannel(String channelId) {
        return channels.get(channelId);
    }

    public Collection<Channel> getChannels() {
        return channels.values();
    }

    public void addMember(User user) {
        members.put(user.getId(), user);
    }

    public User getMember(String userId) {
        return members.get(userId);
    }

    public Collection<User> getMembers() {
        return members.values();
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"id\":\"").append(escape(id)).append("\",");
        sb.append("\"name\":\"").append(escape(name)).append("\",");
        sb.append("\"icon\":\"").append(escape(icon)).append("\",");

        sb.append("\"channels\":[");
        int cIdx = 0;
        for (Channel ch : channels.values()) {
            if (cIdx++ > 0) sb.append(",");
            sb.append(ch.toJson());
        }
        sb.append("],");

        sb.append("\"members\":[");
        int mIdx = 0;
        for (User u : members.values()) {
            if (mIdx++ > 0) sb.append(",");
            sb.append(u.toJson());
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
