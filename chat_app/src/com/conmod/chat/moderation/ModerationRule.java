package com.conmod.chat.moderation;

import com.conmod.chat.model.ModerationCategory;
import com.conmod.chat.model.ModerationVerdict;
import com.conmod.chat.moderation.Content.ImageContent;
import com.conmod.chat.moderation.ScoreAggregator.ModerationDecision;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/**
 * Chain of Responsibility Pattern for Content Moderation Rules.
 * Rules:
 *   1. FastPathRule (regex fast-path, scam, URL shorteners, hot-reloadable)
 *   2. ToxicityRule (deep semantic toxicity, insult, threat, hate)
 *   3. ImageClassRule (promo_flyer, phishing_ui, meme, other_clean)
 *   4. PhishingRule (layout evidence, credential harvesting, login lures)
 *   5. MemeHarassmentRule (multimodal late fusion: meme image + toxic text)
 */
public interface ModerationRule {

    RuleResult evaluate(Content content, ModerationContext context);

    void setNext(ModerationRule next);

    ModerationRule getNext();

    String getRuleName();

    boolean isEnabled();

    void setEnabled(boolean enabled);

    // =========================================================================
    // Moderation Context shared along the chain
    // =========================================================================
    public static class ModerationContext {
        private final Map<String, Object> attributes = new LinkedHashMap<>();
        private ModerationVerdict inferenceVerdict;

        public ModerationContext(ModerationVerdict inferenceVerdict) {
            this.inferenceVerdict = inferenceVerdict;
        }

        public ModerationContext() {
            this(null);
        }

        public ModerationVerdict getInferenceVerdict() { return inferenceVerdict; }
        public void setInferenceVerdict(ModerationVerdict verdict) { this.inferenceVerdict = verdict; }

        public void put(String key, Object val) { attributes.put(key, val); }
        public Object get(String key) { return attributes.get(key); }
        public double getDouble(String key, double fallback) {
            Object o = attributes.get(key);
            if (o instanceof Number) return ((Number) o).doubleValue();
            return fallback;
        }
    }

    // =========================================================================
    // Rule Result
    // =========================================================================
    public static class RuleResult {
        private final String ruleName;
        private final ModerationDecision decision;
        private final double confidence;
        private final String category;
        private final String reason;
        private final long latencyMs;

        public RuleResult(String ruleName, ModerationDecision decision, double confidence, String category, String reason, long latencyMs) {
            this.ruleName = ruleName;
            this.decision = decision;
            this.confidence = confidence;
            this.category = category;
            this.reason = reason;
            this.latencyMs = latencyMs;
        }

        public static RuleResult pass(String ruleName, long latencyMs) {
            return new RuleResult(ruleName, ModerationDecision.APPROVED, 0.01, "clean", "Passed", latencyMs);
        }

        public static RuleResult flag(String ruleName, double confidence, String category, String reason, long latencyMs) {
            return new RuleResult(ruleName, ModerationDecision.FLAGGED, confidence, category, reason, latencyMs);
        }

        public static RuleResult reject(String ruleName, double confidence, String category, String reason, long latencyMs) {
            return new RuleResult(ruleName, ModerationDecision.REJECTED, confidence, category, reason, latencyMs);
        }

        public String getRuleName() { return ruleName; }
        public ModerationDecision getDecision() { return decision; }
        public double getConfidence() { return confidence; }
        public String getCategory() { return category; }
        public String getReason() { return reason; }
        public long getLatencyMs() { return latencyMs; }

        @Override
        public String toString() {
            return ruleName + "[" + decision + ", conf=" + String.format("%.2f", confidence) + ", " + reason + "]";
        }
    }

    // =========================================================================
    // Base Class for Chain of Responsibility
    // =========================================================================
    public static abstract class BaseModerationRule implements ModerationRule {
        private final String ruleName;
        private volatile boolean enabled = true;
        private ModerationRule next;

        public BaseModerationRule(String ruleName) {
            this.ruleName = ruleName;
        }

        @Override
        public String getRuleName() { return ruleName; }

        @Override
        public boolean isEnabled() { return enabled; }

        @Override
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        @Override
        public void setNext(ModerationRule next) { this.next = next; }

        @Override
        public ModerationRule getNext() { return next; }

        /**
         * Evaluates this rule and recurses along the chain, collecting results.
         */
        public void processChain(Content content, ModerationContext context, List<RuleResult> accumulated) {
            if (isEnabled()) {
                RuleResult res = evaluate(content, context);
                if (res != null) {
                    accumulated.add(res);
                }
            }
            if (next != null) {
                if (next instanceof BaseModerationRule) {
                    ((BaseModerationRule) next).processChain(content, context, accumulated);
                } else {
                    RuleResult nextRes = next.evaluate(content, context);
                    if (nextRes != null) accumulated.add(nextRes);
                }
            }
        }
    }

    // =========================================================================
    // Rule 1: FastPathRule (Regex patterns, URL shorteners, scams, hot-reloadable)
    // =========================================================================
    public static class FastPathRule extends BaseModerationRule {
        public static final String NAME = "FastPathRule";

        public static class DynamicPattern {
            public final String rawRegex;
            public final Pattern compiled;
            public final String reason;
            public final ModerationDecision action;

            public DynamicPattern(String rawRegex, String reason, ModerationDecision action) {
                this.rawRegex = rawRegex;
                this.compiled = Pattern.compile(rawRegex, Pattern.CASE_INSENSITIVE);
                this.reason = reason;
                this.action = action;
            }
        }

        private final List<DynamicPattern> dynamicPatterns = new CopyOnWriteArrayList<>();

        public FastPathRule() {
            super(NAME);
            // Default fast-path seed rules
            addPattern("(?i)\\b(kill\\s*yourself|kys|go\\s*die|end\\s*yourself)\\b", "Severe self-harm abuse phrase", ModerationDecision.REJECTED);
            addPattern("(?i)\\b(free\\s+(iphone|gift\\s*card|robux|nitro|v-?bucks))\\b", "Known scam lure pattern", ModerationDecision.REJECTED);
            addPattern("(?i)\\b(crypto\\s+(giveaway|airdrop)|dm\\s+me\\s+to\\s+earn)\\b", "Financial scam pattern", ModerationDecision.REJECTED);
            addPattern("(?i)\\b(super\\s*)?sweepstakes\\b", "Sweepstakes fraud pattern", ModerationDecision.REJECTED);
            addPattern("(?i)\\b(winner\\s+of|chance\\s+to\\s+win)\\b", "Fake prize lure pattern", ModerationDecision.REJECTED);
            addPattern("(?i)\\b((congratulations?|congrats)[!,\\s]*you('ve|\\s+have)?\\s+won|you('ve|\\s+have)?\\s+won\\s+(an?\\s+)?(apple\\s+)?(iphone|ipad|macbook|galaxy|prize|reward|gift)|pay\\s+(\\$[\\d,.]+|\\d+([.,]\\d+)?\\s*(dollars?|usd|eur|gbp)?)\\s+(for\\s+)?(shipping|delivery|handling)|visit\\s+our\\s+sponsors?\\s+page)\\b", "Prize scam & shipping fraud pattern", ModerationDecision.REJECTED);
            addPattern("(?i)\\b(bit\\.ly|tinyurl\\.com|goo\\.gl|t\\.co|is\\.gd|buff\\.ly|tiny\\.cc)\\b", "Unverified URL shortener", ModerationDecision.FLAGGED);
        }

        public void addPattern(String regex, String reason, ModerationDecision action) {
            dynamicPatterns.add(new DynamicPattern(regex, reason, action));
        }

        public List<DynamicPattern> getPatterns() {
            return Collections.unmodifiableList(dynamicPatterns);
        }

        public void clearCustomPatterns() {
            dynamicPatterns.clear();
        }

        @Override
        public RuleResult evaluate(Content content, ModerationContext context) {
            long start = System.currentTimeMillis();
            String text = content.getSearchableText();
            if (text == null || text.isBlank()) {
                return RuleResult.pass(NAME, System.currentTimeMillis() - start);
            }

            for (DynamicPattern dp : dynamicPatterns) {
                if (dp.compiled.matcher(text).find()) {
                    long elapsed = System.currentTimeMillis() - start;
                    if (dp.action == ModerationDecision.REJECTED) {
                        return RuleResult.reject(NAME, 0.99, "fast_path", dp.reason, elapsed);
                    } else {
                        return RuleResult.flag(NAME, 0.75, "fast_path", dp.reason, elapsed);
                    }
                }
            }
            return RuleResult.pass(NAME, System.currentTimeMillis() - start);
        }
    }

    // =========================================================================
    // Rule 2: ToxicityRule (Semantic Toxicity, Threat, Insult, Hate)
    // =========================================================================
    public static class ToxicityRule extends BaseModerationRule {
        public static final String NAME = "ToxicityRule";

        public ToxicityRule() {
            super(NAME);
        }

        @Override
        public RuleResult evaluate(Content content, ModerationContext context) {
            long start = System.currentTimeMillis();
            ModerationVerdict verdict = context.getInferenceVerdict();
            if (verdict == null) {
                return RuleResult.pass(NAME, System.currentTimeMillis() - start);
            }

            Map<ModerationCategory, Double> scores = verdict.getScores();
            double toxic = scores.getOrDefault(ModerationCategory.TOXIC, 0.0);
            double threat = scores.getOrDefault(ModerationCategory.THREAT, 0.0);
            double insult = scores.getOrDefault(ModerationCategory.INSULT, 0.0);
            double hate = scores.getOrDefault(ModerationCategory.IDENTITY_HATE, 0.0);

            long elapsed = System.currentTimeMillis() - start;

            // Block thresholds
            if (threat >= 0.950) return RuleResult.reject(NAME, threat, "threat", "Explicit threat violation", elapsed);
            if (insult >= 0.944) return RuleResult.reject(NAME, insult, "insult", "Harassment & abusive insult", elapsed);
            if (hate >= 0.950) return RuleResult.reject(NAME, hate, "identity_hate", "Hate speech violation", elapsed);
            if (toxic >= 0.990) return RuleResult.reject(NAME, toxic, "toxic", "Severe toxicity violation", elapsed);

            // Review thresholds
            if (threat >= 0.50) return RuleResult.flag(NAME, threat, "threat", "Borderline threatening content", elapsed);
            if (insult >= 0.50) return RuleResult.flag(NAME, insult, "insult", "Borderline insulting remark", elapsed);
            if (hate >= 0.50) return RuleResult.flag(NAME, hate, "identity_hate", "Borderline identity bias", elapsed);
            if (toxic >= 0.50) return RuleResult.flag(NAME, toxic, "toxic", "Borderline toxic language", elapsed);

            return RuleResult.pass(NAME, elapsed);
        }
    }

    // =========================================================================
    // Rule 3: ImageClassRule (Image classification: promo, phishing, meme, clean)
    // =========================================================================
    public static class ImageClassRule extends BaseModerationRule {
        public static final String NAME = "ImageClassRule";

        public ImageClassRule() {
            super(NAME);
        }

        @Override
        public RuleResult evaluate(Content content, ModerationContext context) {
            long start = System.currentTimeMillis();
            if (!content.hasImage()) {
                return RuleResult.pass(NAME, System.currentTimeMillis() - start);
            }
            ModerationVerdict verdict = context.getInferenceVerdict();
            long elapsed = System.currentTimeMillis() - start;
            if (verdict != null && verdict.getFlags().contains("promo_flyer")) {
                return RuleResult.flag(NAME, verdict.getImageConfidence(), "promo_flyer",
                        "Promotional image sent for moderator review", elapsed);
            }
            if (verdict != null && verdict.getReasons() != null) {
                for (String r : verdict.getReasons()) {
                    if (r.contains("visual_class:phishing_ui")) {
                        return RuleResult.flag(NAME, 0.85, "phishing_ui", "Phishing UI layout detected", elapsed);
                    }
                    if (r.contains("visual_class:promo_flyer")) {
                        return RuleResult.flag(NAME, 0.70, "promo_flyer", "Promotional flyer detected", elapsed);
                    }
                }
            }
            return RuleResult.pass(NAME, elapsed);
        }
    }

    // =========================================================================
    // Rule 4: PhishingRule (Layout cues, form fields, credential harvesting)
    // =========================================================================
    public static class PhishingRule extends BaseModerationRule {
        public static final String NAME = "PhishingRule";

        public PhishingRule() {
            super(NAME);
        }

        @Override
        public RuleResult evaluate(Content content, ModerationContext context) {
            long start = System.currentTimeMillis();
            ModerationVerdict verdict = context.getInferenceVerdict();
            long elapsed = System.currentTimeMillis() - start;
            if (verdict != null && verdict.getReasons() != null) {
                for (String r : verdict.getReasons()) {
                    if (r.equalsIgnoreCase("suspicious_phishing_image") || r.toLowerCase().contains("phishing")) {
                        return RuleResult.reject(NAME, 0.92, "phishing", "Credential harvesting / phishing alert", elapsed);
                    }
                }
            }
            return RuleResult.pass(NAME, elapsed);
        }
    }

    // =========================================================================
    // Rule 5: MemeHarassmentRule (Multimodal Late Fusion: Meme + Toxic/Insult Text)
    // =========================================================================
    public static class MemeHarassmentRule extends BaseModerationRule {
        public static final String NAME = "MemeHarassmentRule";

        public MemeHarassmentRule() {
            super(NAME);
        }

        @Override
        public RuleResult evaluate(Content content, ModerationContext context) {
            long start = System.currentTimeMillis();
            ModerationVerdict verdict = context.getInferenceVerdict();
            long elapsed = System.currentTimeMillis() - start;
            if (verdict != null && verdict.getReasons() != null) {
                for (String r : verdict.getReasons()) {
                    if (r.contains("meme_with_flagged_ocr_text") || r.contains("meme_with_harmful_text")) {
                        return RuleResult.reject(NAME, 0.94, "meme_harassment", "Meme targeted harassment detected", elapsed);
                    }
                }
            }
            return RuleResult.pass(NAME, elapsed);
        }
    }

    // =========================================================================
    // Factory Pattern: ModerationRuleFactory
    // =========================================================================
    public static class ModerationRuleFactory {
        public static ModerationRule createDefaultChain() {
            FastPathRule fastPath = new FastPathRule();
            ToxicityRule toxicity = new ToxicityRule();
            ImageClassRule imageClass = new ImageClassRule();
            PhishingRule phishing = new PhishingRule();
            MemeHarassmentRule memeHarassment = new MemeHarassmentRule();

            fastPath.setNext(toxicity);
            toxicity.setNext(imageClass);
            imageClass.setNext(phishing);
            phishing.setNext(memeHarassment);

            return fastPath;
        }
    }
}
