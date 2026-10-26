package com.conmod.discord.moderation;

import com.conmod.discord.model.ContentAttachment;
import com.conmod.discord.model.EvaluationStatus;
import com.conmod.discord.model.ModerationCategory;
import com.conmod.discord.model.ModerationVerdict;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Intelligent local fallback rule engine implementing ConMod policy logic.
 * Ensures the Discord platform remains resilient and functional even if Python is offline.
 * Correctly evaluates content across all 3 policy tiers:
 *   - Accept (< 0.50)
 *   - Moderator Review [0.50, RejectThreshold)
 *   - Reject (>= RejectThreshold)
 */
public class LocalRuleEngineFallback implements IModerationService {

    // Hard violation patterns (Trigger Reject / Block)
    private static final Pattern THREAT_BLOCK = Pattern.compile("(?i)\\b(kill you|murder you|die in a fire|gonna hurt you|bomb|slit your throat|hunt you down|execute you)\\b");
    private static final Pattern INSULT_BLOCK = Pattern.compile("(?i)\\b(absolute foolish idiot|total loser|dumbass|scumbag|disgusting pig|worthless piece of trash)\\b");
    private static final Pattern IDENTITY_HATE_BLOCK = Pattern.compile("(?i)\\b(subhuman|hate your race|racial slur|inferior race|hate your kind)\\b");
    private static final Pattern TOXIC_BLOCK = Pattern.compile("(?i)\\b(fuck you|eat shit|go to hell|toxic piece of shit)\\b");
    private static final Pattern PHISHING_PATTERN = Pattern.compile("(?i)\\b(free nitro|phr33|free steam gift|bit\\.ly|discord-gift|claim now|free giftcard)\\b");

    // Borderline review patterns (Trigger Moderator Review: [0.50, RejectThreshold))
    private static final Pattern THREAT_REVIEW = Pattern.compile("(?i)\\b(fight you|watch out|watch your back|kick your|punch you|beat you up|smack you)\\b");
    private static final Pattern INSULT_REVIEW = Pattern.compile("(?i)\\b(idiot|stupid|moron|loser|ugly|pathetic|clown|trash|jerk|fool|annoying|shut up|get lost|useless|creep)\\b");
    private static final Pattern IDENTITY_HATE_REVIEW = Pattern.compile("(?i)\\b(your kind|people like you|dirty immigrant|go back to your country)\\b");
    private static final Pattern TOXIC_REVIEW = Pattern.compile("(?i)\\b(hate you|sucks|piss off|damn you|crap|screw this|hate this)\\b");

    @Override
    public ModerationVerdict moderate(String text, ContentAttachment attachment) {
        long startTime = System.currentTimeMillis();

        boolean hasText = text != null && !text.trim().isEmpty();
        boolean hasAttachment = attachment != null;

        if (!hasText && hasAttachment) {
            return ModerationVerdict.imageOnlyBypass();
        }

        String safeText = hasText ? text.trim() : "";
        if (safeText.isEmpty()) {
            return ModerationVerdict.clean(0);
        }

        Map<ModerationCategory, Double> scores = new LinkedHashMap<>();
        List<String> reasons = new ArrayList<>();
        String tier = "fallback_engine";

        // Fast-path scam check
        if (PHISHING_PATTERN.matcher(safeText).find()) {
            reasons.add("Phishing / Scam Link Pattern");
            scores.put(ModerationCategory.TOXIC, 0.992);
            scores.put(ModerationCategory.THREAT, 0.05);
            scores.put(ModerationCategory.INSULT, 0.10);
            scores.put(ModerationCategory.IDENTITY_HATE, 0.02);
            return new ModerationVerdict(EvaluationStatus.REJECT, scores, reasons, 
                    System.currentTimeMillis() - startTime, "tier1", 
                    "Scam/Phishing violation detected (Fast Path)", true);
        }

        // 1. Evaluate Threat
        double threatScore = 0.015;
        if (THREAT_BLOCK.matcher(safeText).find()) {
            threatScore = 0.965; // >= 0.950 -> Block
        } else if (THREAT_REVIEW.matcher(safeText).find()) {
            threatScore = 0.760; // [0.50, 0.950) -> Review
        }

        // 2. Evaluate Insult
        double insultScore = 0.018;
        if (INSULT_BLOCK.matcher(safeText).find()) {
            insultScore = 0.952; // >= 0.944 -> Block
        } else if (INSULT_REVIEW.matcher(safeText).find()) {
            insultScore = 0.725; // [0.50, 0.944) -> Review
        }

        // 3. Evaluate Identity Hate
        double hateScore = 0.012;
        if (IDENTITY_HATE_BLOCK.matcher(safeText).find()) {
            hateScore = 0.960; // >= 0.950 -> Block
        } else if (IDENTITY_HATE_REVIEW.matcher(safeText).find()) {
            hateScore = 0.740; // [0.50, 0.950) -> Review
        }

        // 4. Evaluate Toxic
        double toxicScore = 0.025;
        if (TOXIC_BLOCK.matcher(safeText).find()) {
            toxicScore = 0.992; // >= 0.990 -> Block
        } else if (TOXIC_REVIEW.matcher(safeText).find()) {
            toxicScore = 0.810; // [0.50, 0.990) -> Review
        }

        scores.put(ModerationCategory.TOXIC, toxicScore);
        scores.put(ModerationCategory.THREAT, threatScore);
        scores.put(ModerationCategory.INSULT, insultScore);
        scores.put(ModerationCategory.IDENTITY_HATE, hateScore);

        EvaluationStatus verdictStatus = EvaluationStatus.ACCEPT;
        List<String> violations = new ArrayList<>();

        // Check Reject (Block) thresholds first
        for (Map.Entry<ModerationCategory, Double> entry : scores.entrySet()) {
            ModerationCategory cat = entry.getKey();
            double score = entry.getValue();
            if (score >= cat.getRejectThreshold()) {
                verdictStatus = EvaluationStatus.REJECT;
                reasons.add(cat.getKey() + ":" + score);
                violations.add(String.format("%s: %.4f >= %.4f (Block Threshold)", 
                        cat.getDisplayName(), score, cat.getRejectThreshold()));
            }
        }

        // If not blocked, check Review thresholds
        if (verdictStatus != EvaluationStatus.REJECT) {
            for (Map.Entry<ModerationCategory, Double> entry : scores.entrySet()) {
                ModerationCategory cat = entry.getKey();
                double score = entry.getValue();
                if (score >= cat.getReviewThreshold()) {
                    verdictStatus = EvaluationStatus.REVIEW;
                    reasons.add(cat.getKey() + ":" + score);
                    violations.add(String.format("%s: %.4f in [%.2f, %.4f) (Review Threshold)", 
                            cat.getDisplayName(), score, cat.getReviewThreshold(), cat.getRejectThreshold()));
                }
            }
        }

        long latencyMs = Math.max(1, System.currentTimeMillis() - startTime);
        String details = violations.isEmpty() ? "All category scores below 0.50 acceptance threshold." : String.join("; ", violations);

        return new ModerationVerdict(verdictStatus, scores, reasons, latencyMs, tier, details, true);
    }
}
