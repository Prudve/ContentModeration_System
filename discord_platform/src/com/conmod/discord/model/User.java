package com.conmod.discord.model;

/**
 * Represents a Discord User or Bot in the server.
 */
public class User {
    private final String id;
    private String username;
    private String discriminator; // e.g. "1337"
    private String avatarColor;    // e.g. "#5865F2"
    private String avatarUrl;      // Optional custom image URL
    private String status;         // "online", "idle", "dnd"
    private final boolean isBot;
    private String role;           // "Member", "Moderator", "Admin", "AutoMod"

    public User(String id, String username, String discriminator, String avatarColor, String avatarUrl, String status, boolean isBot, String role) {
        this.id = id;
        this.username = username != null ? username : "DiscordUser";
        this.discriminator = discriminator != null ? discriminator : "0001";
        this.avatarColor = avatarColor != null ? avatarColor : "#5865F2";
        this.avatarUrl = avatarUrl;
        this.status = status != null ? status : "online";
        this.isBot = isBot;
        this.role = role != null ? role : (isBot ? "Bot" : "Member");
    }

    public static User createDefaultUser(String username) {
        String randomTag = String.format("%04d", (int)(Math.random() * 9000) + 1000);
        String[] colors = {"#5865F2", "#57F287", "#FEE75C", "#EB459E", "#ED4245", "#9B59B6"};
        String color = colors[(int)(Math.random() * colors.length)];
        return new User("user-" + System.currentTimeMillis(), username, randomTag, color, null, "online", false, "Member");
    }

    public static User createAutoModBot() {
        return new User("bot-automod", "ConMod AutoMod", "0000", "#ED4245", null, "online", true, "AutoMod AI");
    }

    public String getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        if (username != null && !username.trim().isEmpty()) {
            this.username = username.trim();
        }
    }

    public String getDiscriminator() {
        return discriminator;
    }

    public String getAvatarColor() {
        return avatarColor;
    }

    public void setAvatarColor(String avatarColor) {
        this.avatarColor = avatarColor;
    }

    public String getAvatarUrl() {
        return avatarUrl;
    }

    public void setAvatarUrl(String avatarUrl) {
        this.avatarUrl = avatarUrl;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public boolean isBot() {
        return isBot;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getDisplayTag() {
        return username + "#" + discriminator;
    }

    public String toJson() {
        return "{" +
                "\"id\":\"" + escape(id) + "\"," +
                "\"username\":\"" + escape(username) + "\"," +
                "\"discriminator\":\"" + escape(discriminator) + "\"," +
                "\"avatarColor\":\"" + escape(avatarColor) + "\"," +
                "\"avatarUrl\":" + (avatarUrl != null ? "\"" + escape(avatarUrl) + "\"" : "null") + "," +
                "\"status\":\"" + escape(status) + "\"," +
                "\"isBot\":" + isBot + "," +
                "\"role\":\"" + escape(role) + "\"" +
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
