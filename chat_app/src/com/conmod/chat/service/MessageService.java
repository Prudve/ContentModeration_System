package com.conmod.chat.service;

import com.conmod.chat.model.*;
import com.conmod.chat.moderation.IModerationService;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Core application service managing the message posting workflow,
 * executing content moderation checks, broadcasting real-time events,
 * and routing items requiring review to the ModerationQueueService.
 */
public class MessageService {
    private final GuildManager guildManager;
    private final IModerationService moderationService;
    private final EventBroadcaster eventBroadcaster;
    private final ModerationQueueService queueService;

    // Statistics counters
    private final AtomicInteger totalScanned = new AtomicInteger(0);
    private final AtomicInteger totalAllowed = new AtomicInteger(0);
    private final AtomicInteger totalFlagged = new AtomicInteger(0);
    private final AtomicInteger totalBlocked = new AtomicInteger(0);

    public MessageService(GuildManager guildManager, 
                          IModerationService moderationService, 
                          EventBroadcaster eventBroadcaster,
                          ModerationQueueService queueService) {
        this.guildManager = guildManager;
        this.moderationService = moderationService;
        this.eventBroadcaster = eventBroadcaster;
        this.queueService = queueService;
    }

    public MessageService(GuildManager guildManager, 
                          IModerationService moderationService, 
                          EventBroadcaster eventBroadcaster) {
        this(guildManager, moderationService, eventBroadcaster, new ModerationQueueService());
    }

    public ModerationQueueService getQueueService() {
        return queueService;
    }

    /**
     * Executes the complete moderation and posting workflow for a new message.
     */
    public synchronized MessagePostingResult postMessage(String channelId, User author, String content, ContentAttachment attachment) {
        Channel targetChannel = guildManager.getChannel(channelId);
        if (targetChannel == null) {
            targetChannel = guildManager.getChannel("ch-general");
        }

        // Validate presence of at least text or attachment
        boolean hasText = content != null && !content.trim().isEmpty();
        boolean hasAttachment = attachment != null;

        if (!hasText && !hasAttachment) {
            return MessagePostingResult.blocked(
                null, 
                "Cannot send an empty message. Please enter text or attach an image."
            );
        }

        totalScanned.incrementAndGet();

        // 1. Run Content Moderation Check
        ModerationVerdict verdict = moderationService.moderate(content, attachment);

        // 2. Handle Decision: REJECT (BLOCK)
        if (verdict.isBlocked()) {
            totalBlocked.incrementAndGet();

            // DO NOT POST to the target channel!
            // Post an audit incident to #🛡️-moderation-logs
            Channel logsChannel = guildManager.getChannel("ch-logs");
            if (logsChannel != null) {
                String logText = String.format("🛑 **[AutoMod Intercept]** Message from **@%s** in **#%s** was **DROPPED**.\n> Violations: `%s`",
                        author.getUsername(), targetChannel.getName(), verdict.getViolationDetails());
                Message logMessage = Message.createSystemAlert(logsChannel.getId(), guildManager.getAutoModBot(), logText);
                logsChannel.addMessage(logMessage);

                // Broadcast the log entry
                eventBroadcaster.broadcast("message_created", logMessage.toJson());
            }

            // Return blocked result with specific alert message for the user
            String alert = "🛑 AutoMod: Your message was not posted because it exceeded community guidelines.\nDetails: " + verdict.getViolationDetails();
            return MessagePostingResult.blocked(verdict, alert);
        }

        // 3. Handle Decision: REVIEW (FLAGGED - Send to JavaFX Desktop Review Queue)
        if (verdict.isReview()) {
            totalFlagged.incrementAndGet();

            String messageId = "msg-" + UUID.randomUUID().toString().substring(0, 8);
            Message pendingMessage = new Message(
                messageId,
                targetChannel.getId(),
                author,
                content,
                attachment,
                System.currentTimeMillis(),
                verdict,
                MessageStatus.PENDING_REVIEW,
                false
            );

            // Add to Moderation Review Queue for JavaFX Desktop App / Admin review
            ReviewItem reviewItem = queueService.enqueue(pendingMessage, verdict, targetChannel.getName());

            // Log notice to #🛡️-moderation-logs
            Channel logsChannel = guildManager.getChannel("ch-logs");
            if (logsChannel != null) {
                String logText = String.format("⚠️ **[AutoMod Review Queue]** Message from **@%s** in **#%s** was sent to the **Moderator Review Queue**.\n> Details: `%s`",
                        author.getUsername(), targetChannel.getName(), verdict.getViolationDetails());
                Message logMessage = Message.createSystemAlert(logsChannel.getId(), guildManager.getAutoModBot(), logText);
                logsChannel.addMessage(logMessage);
                eventBroadcaster.broadcast("message_created", logMessage.toJson());
            }

            // Broadcast real-time review_queued event to JavaFX desktop applications & dashboard
            eventBroadcaster.broadcast("review_queued", reviewItem.toJson());

            String userNotice = "⏳ AutoMod Notice: Your message was flagged for moderator review and sent to the administrator review queue.\nDetails: " + verdict.getViolationDetails();
            return MessagePostingResult.reviewPending(reviewItem.getId(), pendingMessage, verdict, userNotice);
        }

        // 4. Handle Decision: ACCEPT (CLEAN)
        totalAllowed.incrementAndGet();
        String messageId = "msg-" + UUID.randomUUID().toString().substring(0, 8);
        Message cleanMessage = new Message(
            messageId,
            targetChannel.getId(),
            author,
            content,
            attachment,
            System.currentTimeMillis(),
            verdict,
            MessageStatus.POSTED,
            false
        );

        targetChannel.addMessage(cleanMessage);

        // Broadcast to all active clients
        eventBroadcaster.broadcast("message_created", cleanMessage.toJson());
        return MessagePostingResult.success(cleanMessage, verdict);
    }

    /**
     * Approves a message in the review queue (invoked by JavaFX Admin Desktop App).
     */
    public synchronized ReviewItem approveMessage(String reviewId, String moderator, String note) {
        ReviewItem item = queueService.resolve(reviewId, "APPROVE", moderator, note);
        if (item == null) return null;

        Message msg = item.getMessage();
        Channel channel = guildManager.getChannel(item.getChannelId());
        if (channel != null && msg != null) {
            Message approvedMsg = new Message(
                msg.getId(),
                msg.getChannelId(),
                msg.getAuthor(),
                msg.getContent(),
                msg.getAttachment(),
                msg.getTimestamp(),
                msg.getVerdict(),
                MessageStatus.APPROVED,
                false
            );
            channel.addMessage(approvedMsg);

            // Broadcast the approved message to all Chat application clients!
            eventBroadcaster.broadcast("message_created", approvedMsg.toJson());

            // Log approval to #🛡️-moderation-logs
            Channel logsChannel = guildManager.getChannel("ch-logs");
            if (logsChannel != null) {
                String logText = String.format("✅ **[Moderator Approved]** Message from **@%s** in **#%s** was **APPROVED** by **%s**.\n> Note: `%s`",
                        msg.getAuthor().getUsername(), channel.getName(), moderator, (note != null && !note.isEmpty()) ? note : "Compliant");
                Message logMessage = Message.createSystemAlert(logsChannel.getId(), guildManager.getAutoModBot(), logText);
                logsChannel.addMessage(logMessage);
                eventBroadcaster.broadcast("message_created", logMessage.toJson());
            }
        }

        // Broadcast review_resolved event to all admin clients
        eventBroadcaster.broadcast("review_resolved", item.toJson());
        return item;
    }

    /**
     * Rejects a message in the review queue (invoked by JavaFX Admin Desktop App).
     */
    public synchronized ReviewItem rejectMessage(String reviewId, String moderator, String note) {
        ReviewItem item = queueService.resolve(reviewId, "REJECT", moderator, note);
        if (item == null) return null;

        Message msg = item.getMessage();
        Channel logsChannel = guildManager.getChannel("ch-logs");
        if (logsChannel != null && msg != null) {
            String logText = String.format("🛑 **[Moderator Rejected]** Message from **@%s** in **#%s** was **REJECTED** by **%s**.\n> Reason: `%s`",
                    msg.getAuthor().getUsername(), item.getChannelName(), moderator, (note != null && !note.isEmpty()) ? note : "Violation confirmed");
            Message logMessage = Message.createSystemAlert(logsChannel.getId(), guildManager.getAutoModBot(), logText);
            logsChannel.addMessage(logMessage);
            eventBroadcaster.broadcast("message_created", logMessage.toJson());
        }

        // Broadcast review_resolved event
        eventBroadcaster.broadcast("review_resolved", item.toJson());
        return item;
    }

    public String getStatsJson() {
        return "{" +
                "\"totalScanned\":" + totalScanned.get() + "," +
                "\"totalAllowed\":" + totalAllowed.get() + "," +
                "\"totalFlagged\":" + totalFlagged.get() + "," +
                "\"totalBlocked\":" + totalBlocked.get() + "," +
                "\"pendingReviews\":" + queueService.getPendingCount() + "," +
                "\"approvedByModerator\":" + queueService.getApprovedCount() + "," +
                "\"rejectedByModerator\":" + queueService.getRejectedCount() +
                "}";
    }

    public IModerationService getModerationService() {
        return moderationService;
    }
}
