package com.conmod.chat.moderation;

import com.conmod.chat.model.ContentAttachment;
import com.conmod.chat.model.ModerationVerdict;

/**
 * Strategy interface for content moderation services.
 * Follows the Dependency Inversion Principle.
 */
public interface IModerationService {
    /**
     * Moderates text and/or media attachments against ConMod thresholds.
     * 
     * @param text The text comment or message body.
     * @param attachment Optional media/image attachment.
     * @return ModerationVerdict containing decision (ACCEPT, REVIEW, REJECT), scores, and reasons.
     */
    ModerationVerdict moderate(String text, ContentAttachment attachment);
}
