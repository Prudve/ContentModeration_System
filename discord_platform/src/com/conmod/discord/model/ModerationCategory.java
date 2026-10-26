package com.conmod.discord.model;

/**
 * Defines moderation categories and their exact calibrated decision thresholds:
 * 
 * Category       | Accept      | Moderator review    | Reject (block)
 * ---------------+-------------+---------------------+----------------
 * Toxic          | Below 0.50  | 0.50 to below 0.99  | 0.99 and above
 * Threat         | Below 0.50  | 0.50 to below 0.950 | 0.950 and above
 * Insult         | Below 0.50  | 0.50 to below 0.944 | 0.944 and above
 * Identity hate  | Below 0.50  | 0.50 to below 0.950 | 0.950 and above
 */
public enum ModerationCategory {
    TOXIC("Toxic", "toxic", 0.99, 0.50),
    THREAT("Threat", "threat", 0.950, 0.50),
    INSULT("Insult", "insult", 0.944, 0.50),
    IDENTITY_HATE("Identity hate", "identity_hate", 0.950, 0.50);

    private final String displayName;
    private final String key;
    private final double rejectThreshold;
    private final double reviewThreshold;

    ModerationCategory(String displayName, String key, double rejectThreshold, double reviewThreshold) {
        this.displayName = displayName;
        this.key = key;
        this.rejectThreshold = rejectThreshold;
        this.reviewThreshold = reviewThreshold;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getKey() {
        return key;
    }

    public double getRejectThreshold() {
        return rejectThreshold;
    }

    public double getReviewThreshold() {
        return reviewThreshold;
    }

    /**
     * Evaluates a raw probability score [0.0, 1.0] against this category's thresholds.
     */
    public EvaluationStatus evaluate(double score) {
        if (score >= rejectThreshold) {
            return EvaluationStatus.REJECT;
        } else if (score >= reviewThreshold) {
            return EvaluationStatus.REVIEW;
        } else {
            return EvaluationStatus.ACCEPT;
        }
    }

    public static ModerationCategory fromKey(String key) {
        if (key == null) return null;
        for (ModerationCategory cat : values()) {
            if (cat.key.equalsIgnoreCase(key) || cat.name().equalsIgnoreCase(key)) {
                return cat;
            }
        }
        return null;
    }
}
