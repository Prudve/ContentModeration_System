package com.conmod.chat.moderation;

import com.conmod.chat.model.ContentAttachment;
import com.conmod.chat.model.EvaluationStatus;
import com.conmod.chat.model.ModerationCategory;
import com.conmod.chat.model.ModerationVerdict;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Intelligent local fallback rule engine implementing ConMod policy logic.
 * Ensures the Chat platform remains resilient and functional even if Python is offline.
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
    private static final Pattern PHISHING_PATTERN = Pattern.compile("(?i)\\b(free giftcard|phr33|free steam gift|bit\\.ly|chat-gift|claim now|free giftcard)\\b");
    private static final Pattern SCAM_PATTERN = Pattern.compile("(?i)\\b((congratulations?|congrats)[!,\\s]*you('ve|\\s+have)?\\s+won|you('ve|\\s+have)?\\s+won\\s+(an?\\s+)?(apple\\s+)?(iphone|ipad|macbook|galaxy|prize|reward|gift)|pay\\s+(\\$[\\d,.]+|\\d+([.,]\\d+)?\\s*(dollars?|usd|eur|gbp)?)\\s+(for\\s+)?(shipping|delivery|handling)|visit\\s+our\\s+sponsors?\\s+page|click\\s+(on\\s+)?['\"]?(ok|yes|here)['\"]?\\s+to\\s+(visit|claim|win|get)|delivered\\s+within\\s+\\d+\\s+to\\s+\\d+\\s+days\\s+by\\s+(the\\s+)?courier)\\b");

    // Borderline review patterns (Trigger Moderator Review: [0.50, RejectThreshold))
    private static final Pattern THREAT_REVIEW = Pattern.compile("(?i)\\b(fight you|watch out|watch your back|kick your|punch you|beat you up|smack you)\\b");
    private static final Pattern INSULT_REVIEW = Pattern.compile("(?i)\\b(idiot|stupid|moron|loser|ugly|pathetic|clown|trash|jerk|fool|annoying|shut up|get lost|useless|creep)\\b");
    private static final Pattern IDENTITY_HATE_REVIEW = Pattern.compile("(?i)\\b(your kind|people like you|dirty immigrant|go back to your country)\\b");
    private static final Pattern TOXIC_REVIEW = Pattern.compile("(?i)\\b(hate you|sucks|piss off|damn you|crap|screw this|hate this)\\b");

    private volatile String activeContext = "standard";

    public void setActiveContext(String context) {
        if (context != null && !context.isBlank()) {
            this.activeContext = context.trim().toLowerCase();
        }
    }

    public String getActiveContext() {
        return activeContext;
    }

    private double getContextRejectThreshold(ModerationCategory cat) {
        if ("academic".equals(activeContext)) {
            return switch (cat) {
                case TOXIC -> 0.850;
                case THREAT, INSULT, IDENTITY_HATE -> 0.800;
            };
        }
        if ("friendly".equals(activeContext)) {
            return switch (cat) {
                case TOXIC -> 0.999;
                case THREAT -> 0.985;
                case INSULT -> 0.990;
                case IDENTITY_HATE -> 0.975;
            };
        }
        return cat.getRejectThreshold();
    }

    private double getContextReviewThreshold(ModerationCategory cat) {
        if ("academic".equals(activeContext)) {
            return switch (cat) {
                case TOXIC -> 0.350;
                case THREAT, INSULT, IDENTITY_HATE -> 0.300;
            };
        }
        if ("friendly".equals(activeContext)) {
            return switch (cat) {
                case TOXIC -> 0.985;
                case THREAT -> 0.750;
                case INSULT -> 0.975;
                case IDENTITY_HATE -> 0.700;
            };
        }
        return cat.getReviewThreshold();
    }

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
        if (PHISHING_PATTERN.matcher(safeText).find() || SCAM_PATTERN.matcher(safeText).find()) {
            reasons.add("scam_phrase:prize_scam_pattern");
            scores.put(ModerationCategory.TOXIC, 0.992);
            scores.put(ModerationCategory.THREAT, 0.05);
            scores.put(ModerationCategory.INSULT, 0.10);
            scores.put(ModerationCategory.IDENTITY_HATE, 0.02);
            return new ModerationVerdict(EvaluationStatus.REJECT, scores, reasons, 
                    System.currentTimeMillis() - startTime, "Tier 1 (Fast-Path Regex)", 
                    "Scam/Phishing violation detected (Fast Path)", true,
                    Collections.singletonList("scam_phrase"), null, null, 0.99, null, 0.99);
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

        if ("friendly".equals(activeContext)) {
            // In friendly mode, casual banter profanity (e.g. shit, bullshit, bastard, fuck, crap) is allowed
            // unless accompanied by genuine threat or identity hate
            String lower = safeText.toLowerCase();
            boolean isBanter = lower.matches(".*\\b(shit|bullshit|bastard|bastards|crap|damn|dammit|ass|badass|piss|hell|dick|bitch|fuck)\\b.*");
            if (isBanter && threatScore < 0.750 && hateScore < 0.700) {
                toxicScore = Math.min(toxicScore, 0.05);
                insultScore = Math.min(insultScore, 0.05);
            }
        }

        scores.put(ModerationCategory.TOXIC, toxicScore);
        scores.put(ModerationCategory.THREAT, threatScore);
        scores.put(ModerationCategory.INSULT, insultScore);
        scores.put(ModerationCategory.IDENTITY_HATE, hateScore);

        EvaluationStatus verdictStatus = EvaluationStatus.ACCEPT;
        List<String> violations = new ArrayList<>();

        // Check Reject (Block) thresholds first using context
        for (Map.Entry<ModerationCategory, Double> entry : scores.entrySet()) {
            ModerationCategory cat = entry.getKey();
            double score = entry.getValue();
            double rejectThresh = getContextRejectThreshold(cat);
            if (score >= rejectThresh) {
                verdictStatus = EvaluationStatus.REJECT;
                reasons.add(cat.getKey() + ":" + score);
                violations.add(String.format("%s: %.4f >= %.4f (Block Threshold [%s])", 
                        cat.getDisplayName(), score, rejectThresh, activeContext));
            }
        }

        // If not blocked, check Review thresholds using context
        if (verdictStatus != EvaluationStatus.REJECT) {
            for (Map.Entry<ModerationCategory, Double> entry : scores.entrySet()) {
                ModerationCategory cat = entry.getKey();
                double score = entry.getValue();
                double reviewThresh = getContextReviewThreshold(cat);
                double rejectThresh = getContextRejectThreshold(cat);
                if (score >= reviewThresh) {
                    verdictStatus = EvaluationStatus.REVIEW;
                    reasons.add(cat.getKey() + ":" + score);
                    violations.add(String.format("%s: %.4f in [%.2f, %.4f) (Review Threshold [%s])", 
                            cat.getDisplayName(), score, reviewThresh, rejectThresh, activeContext));
                }
            }
        }

        long latencyMs = Math.max(1, System.currentTimeMillis() - startTime);
        String details = violations.isEmpty() ? "All category scores below acceptance threshold for " + activeContext + " context." : String.join("; ", violations);

        return new ModerationVerdict(verdictStatus, scores, reasons, latencyMs, tier, details, true);
    }
}
