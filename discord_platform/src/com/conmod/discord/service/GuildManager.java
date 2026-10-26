package com.conmod.discord.service;

import com.conmod.discord.model.*;

import java.util.Collection;

/**
 * Manages Discord Guild (server) state, channels, and active members.
 */
public class GuildManager {
    private final Guild guild;
    private final User autoModBot;
    private final User defaultModerator;

    public GuildManager() {
        this.guild = new Guild("guild-conmod", "ConMod Moderation Central", "🛡️");
        this.autoModBot = User.createAutoModBot();
        this.defaultModerator = new User("user-mod", "Alex_Mod", "1337", "#57F287", null, "online", false, "Moderator");

        initChannels();
        initMembers();
        initStarterMessages();
    }

    private void initChannels() {
        guild.addChannel(new Channel("ch-general", "general", "General discussion with live ConMod multi-tier moderation", ChannelType.TEXT));
        guild.addChannel(new Channel("ch-ai", "ai-discussion", "Deep-dive into DistilRoBERTa, OCR, and moderation algorithms", ChannelType.TEXT));
        guild.addChannel(new Channel("ch-media", "memes-and-media", "Share images and memes (Images are freely permitted!)", ChannelType.TEXT));
        guild.addChannel(new Channel("ch-logs", "🛡️-moderation-logs", "Real-time audit log of blocked content, flags, and AutoMod actions", ChannelType.AUDIT_LOGS));
    }

    private void initMembers() {
        guild.addMember(autoModBot);
        guild.addMember(defaultModerator);
        guild.addMember(new User("user-1", "Sarah_Dev", "4092", "#EB459E", null, "idle", false, "Member"));
        guild.addMember(new User("user-2", "CyberKnight", "9102", "#FEE75C", null, "dnd", false, "Member"));
    }

    private void initStarterMessages() {
        Channel general = guild.getChannel("ch-general");
        if (general != null) {
            Message welcome = new Message(
                "msg-init-1",
                "ch-general",
                autoModBot,
                "👋 Welcome to the **ConMod Discord Clone**! All text posts are evaluated in real-time against our calibrated threshold policy (Toxic, Threat, Insult, Identity Hate). Images can be posted freely!",
                null,
                System.currentTimeMillis() - 3600000,
                ModerationVerdict.clean(15),
                MessageStatus.POSTED,
                false
            );
            general.addMessage(welcome);

            Message modTip = new Message(
                "msg-init-2",
                "ch-general",
                defaultModerator,
                "Hey everyone! Feel free to test sending friendly messages, attaching photos, or testing the moderation threshold limits to see AutoMod drop illegal posts.",
                null,
                System.currentTimeMillis() - 1800000,
                ModerationVerdict.clean(12),
                MessageStatus.POSTED,
                false
            );
            general.addMessage(modTip);
        }

        Channel logs = guild.getChannel("ch-logs");
        if (logs != null) {
            logs.addMessage(new Message(
                "msg-log-init",
                "ch-logs",
                autoModBot,
                "🟢 [System Ready] ConMod Automated Moderation Pipeline initialized. Real-time inference active.",
                null,
                System.currentTimeMillis() - 3600000,
                null,
                MessageStatus.POSTED,
                true
            ));
        }
    }

    public Guild getGuild() {
        return guild;
    }

    public Channel getChannel(String channelId) {
        return guild.getChannel(channelId);
    }

    public Collection<Channel> getChannels() {
        return guild.getChannels();
    }

    public User getAutoModBot() {
        return autoModBot;
    }

    public User getDefaultModerator() {
        return defaultModerator;
    }
}
