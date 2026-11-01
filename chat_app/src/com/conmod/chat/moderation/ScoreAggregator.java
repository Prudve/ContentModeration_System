package com.conmod.chat.moderation;

import com.conmod.chat.model.EvaluationStatus;
import com.conmod.chat.moderation.ModerationRule.RuleResult;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Strategy Pattern for Score Aggregation.
 * Combines results from the rule chain into a final Moderation Decision:
 * Approved, Flagged, or Rejected using Maximum, Weighted, or Rule-Based strategies.
 */
public final class ScoreAggregator {

    public enum ModerationDecision {
        APPROVED(EvaluationStatus.ACCEPT, "Approved"),
        FLAGGED(EvaluationStatus.REVIEW, "Flagged for Review"),
        REJECTED(EvaluationStatus.REJECT, "Rejected");

        private final EvaluationStatus evaluationStatus;
        private final String label;

        ModerationDecision(EvaluationStatus status, String label) {
            this.evaluationStatus = status;
            this.label = label;
        }

        public EvaluationStatus toEvaluationStatus() {
            return evaluationStatus;
        }

        public String getLabel() {
            return label;
        }

        public static ModerationDecision fromEvaluationStatus(EvaluationStatus status) {
            if (status == null) return APPROVED;
            switch (status) {
                case ACCEPT: return APPROVED;
                case REVIEW: return FLAGGED;
                case REJECT: return REJECTED;
                default: return APPROVED;
            }
        }
    }

    /**
     * Strategy Interface for aggregation.
     */
    public interface ScoreAggregationStrategy {
        String getName();
        ModerationDecision aggregate(List<RuleResult> results, Map<String, Object> config);
    }

    // =========================================================================
    // Strategy 1: Maximum Severity Score Strategy
    // =========================================================================
    public static class MaxScoreStrategy implements ScoreAggregationStrategy {
        public static final String NAME = "MAX";
        private final double blockThreshold;
        private final double reviewThreshold;

        public MaxScoreStrategy(double blockThreshold, double reviewThreshold) {
            this.blockThreshold = blockThreshold;
            this.reviewThreshold = reviewThreshold;
        }

        public MaxScoreStrategy() {
            this(0.95, 0.50);
        }

        @Override
        public String getName() {
            return NAME;
        }

        @Override
        public ModerationDecision aggregate(List<RuleResult> results, Map<String, Object> config) {
            if (results == null || results.isEmpty()) {
                return ModerationDecision.APPROVED;
            }
            double maxConfidence = 0.0;
            boolean hasExplicitReject = false;
            boolean hasExplicitFlag = false;

            for (RuleResult r : results) {
                if (r == null) continue;
                if (r.getDecision() == ModerationDecision.REJECTED) hasExplicitReject = true;
                if (r.getDecision() == ModerationDecision.FLAGGED) hasExplicitFlag = true;
                if (r.getConfidence() > maxConfidence) {
                    maxConfidence = r.getConfidence();
                }
            }

            if (hasExplicitReject || maxConfidence >= blockThreshold) {
                return ModerationDecision.REJECTED;
            }
            if (hasExplicitFlag || maxConfidence >= reviewThreshold) {
                return ModerationDecision.FLAGGED;
            }
            return ModerationDecision.APPROVED;
        }
    }

    // =========================================================================
    // Strategy 2: Weighted Composite Score Strategy
    // =========================================================================
    public static class WeightedScoreStrategy implements ScoreAggregationStrategy {
        public static final String NAME = "WEIGHTED";
        private final double blockThreshold;
        private final double reviewThreshold;

        public WeightedScoreStrategy(double blockThreshold, double reviewThreshold) {
            this.blockThreshold = blockThreshold;
            this.reviewThreshold = reviewThreshold;
        }

        public WeightedScoreStrategy() {
            this(0.75, 0.45);
        }

        @Override
        public String getName() {
            return NAME;
        }

        @Override
        public ModerationDecision aggregate(List<RuleResult> results, Map<String, Object> config) {
            if (results == null || results.isEmpty()) {
                return ModerationDecision.APPROVED;
            }
            double weightedSum = 0.0;
            double totalWeight = 0.0;
            boolean hasExplicitReject = false;

            for (RuleResult r : results) {
                if (r == null) continue;
                if (r.getDecision() == ModerationDecision.REJECTED) {
                    hasExplicitReject = true;
                }
                double weight = getWeightForRule(r.getRuleName());
                weightedSum += (r.getConfidence() * weight);
                totalWeight += weight;
            }

            if (hasExplicitReject) {
                return ModerationDecision.REJECTED;
            }

            double composite = totalWeight > 0 ? (weightedSum / totalWeight) : 0.0;
            if (composite >= blockThreshold) {
                return ModerationDecision.REJECTED;
            }
            if (composite >= reviewThreshold) {
                return ModerationDecision.FLAGGED;
            }
            return ModerationDecision.APPROVED;
        }

        private double getWeightForRule(String ruleName) {
            if (ruleName == null) return 1.0;
            switch (ruleName) {
                case "FastPathRule": return 2.0;
                case "ToxicityRule": return 1.5;
                case "PhishingRule": return 1.5;
                case "MemeHarassmentRule": return 1.2;
                case "ImageClassRule": return 1.0;
                default: return 1.0;
            }
        }
    }

    // =========================================================================
    // Strategy 3: Deterministic Rule-Based Priority Strategy
    // =========================================================================
    public static class RuleBasedStrategy implements ScoreAggregationStrategy {
        public static final String NAME = "RULE_BASED";

        @Override
        public String getName() {
            return NAME;
        }

        @Override
        public ModerationDecision aggregate(List<RuleResult> results, Map<String, Object> config) {
            if (results == null || results.isEmpty()) {
                return ModerationDecision.APPROVED;
            }
            boolean anyReview = false;
            for (RuleResult r : results) {
                if (r == null) continue;
                if (r.getDecision() == ModerationDecision.REJECTED) {
                    return ModerationDecision.REJECTED;
                }
                if (r.getDecision() == ModerationDecision.FLAGGED) {
                    anyReview = true;
                }
            }
            return anyReview ? ModerationDecision.FLAGGED : ModerationDecision.APPROVED;
        }
    }

    // =========================================================================
    // Aggregator Context
    // =========================================================================
    private volatile ScoreAggregationStrategy strategy;

    public ScoreAggregator(ScoreAggregationStrategy strategy) {
        this.strategy = Objects.requireNonNull(strategy);
    }

    public ScoreAggregator() {
        this(new RuleBasedStrategy());
    }

    public ScoreAggregationStrategy getStrategy() {
        return strategy;
    }

    public void setStrategy(ScoreAggregationStrategy strategy) {
        this.strategy = Objects.requireNonNull(strategy);
    }

    public void setStrategyByName(String name) {
        if (name == null) return;
        String upper = name.trim().toUpperCase();
        switch (upper) {
            case "MAX":
                setStrategy(new MaxScoreStrategy());
                break;
            case "WEIGHTED":
                setStrategy(new WeightedScoreStrategy());
                break;
            case "RULE_BASED":
            default:
                setStrategy(new RuleBasedStrategy());
                break;
        }
    }

    public ModerationDecision aggregate(List<RuleResult> results, Map<String, Object> config) {
        return strategy.aggregate(results, config);
    }
}
