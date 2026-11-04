package com.conmod.chat.model;

import java.util.*;

/**
 * Encapsulates the complete moderation evaluation outcome for a message.
 */
public class ModerationVerdict {
    private final EvaluationStatus status;
    private final Map<ModerationCategory, Double> scores;
    private final List<String> reasons;
    private final long latencyMs;
    private final String evaluatedTier;
    private final String violationDetails;
    private final boolean fallback;
    private final List<String> flags;
    private final String traceId;
    private final String imageClass;
    private final double imageConfidence;
    private final String imageModelVersion;
    private final double confidence;
    private final Map<String, Double> imageScores;
    private final Double ocrConfidence;
    private final String ocrText;
    private final List<DetectionFlag> detectedFlags;
    private final String context;
    private final ImageLayoutEvidence layoutEvidence;

    public ModerationVerdict(EvaluationStatus status, 
                             Map<ModerationCategory, Double> scores, 
                             List<String> reasons, 
                             long latencyMs, 
                             String evaluatedTier, 
                             String violationDetails,
                             boolean fallback) {
        this(status, scores, reasons, latencyMs, evaluatedTier, violationDetails, fallback,
                Collections.emptyList(), null, null, 0.0, null, 0.0);
    }

    public ModerationVerdict(EvaluationStatus status,
                             Map<ModerationCategory, Double> scores,
                             List<String> reasons, long latencyMs,
                             String evaluatedTier, String violationDetails,
                             boolean fallback, List<String> flags, String traceId,
                             String imageClass, double imageConfidence,
                             String imageModelVersion) {
        this(status, scores, reasons, latencyMs, evaluatedTier, violationDetails, fallback,
                flags, traceId, imageClass, imageConfidence, imageModelVersion, 0.0);
    }

    public ModerationVerdict(EvaluationStatus status,
                             Map<ModerationCategory, Double> scores,
                             List<String> reasons, long latencyMs,
                             String evaluatedTier, String violationDetails,
                             boolean fallback, List<String> flags, String traceId,
                             String imageClass, double imageConfidence,
                             String imageModelVersion, double confidence) {
        this(status, scores, reasons, latencyMs, evaluatedTier, violationDetails, fallback,
                flags, traceId, imageClass, imageConfidence, imageModelVersion, confidence,
                Collections.emptyMap(), null, null, Collections.emptyList(), null);
    }

    public ModerationVerdict(EvaluationStatus status,
                             Map<ModerationCategory, Double> scores,
                             List<String> reasons, long latencyMs,
                             String evaluatedTier, String violationDetails,
                             boolean fallback, List<String> flags, String traceId,
                             String imageClass, double imageConfidence,
                             String imageModelVersion, double confidence,
                             Map<String, Double> imageScores, Double ocrConfidence,
                             String ocrText, List<DetectionFlag> detectedFlags, String context) {
        this(status, scores, reasons, latencyMs, evaluatedTier, violationDetails, fallback,
                flags, traceId, imageClass, imageConfidence, imageModelVersion, confidence,
                imageScores, ocrConfidence, ocrText, detectedFlags, context, null);
    }

    public ModerationVerdict(EvaluationStatus status,
                             Map<ModerationCategory, Double> scores,
                             List<String> reasons, long latencyMs,
                             String evaluatedTier, String violationDetails,
                             boolean fallback, List<String> flags, String traceId,
                             String imageClass, double imageConfidence,
                             String imageModelVersion, double confidence,
                             Map<String, Double> imageScores, Double ocrConfidence,
                             String ocrText, List<DetectionFlag> detectedFlags, String context,
                             ImageLayoutEvidence layoutEvidence) {
        this.status = status;
        this.scores = scores != null ? Collections.unmodifiableMap(new LinkedHashMap<>(scores)) : Collections.emptyMap();
        this.reasons = reasons != null ? Collections.unmodifiableList(new ArrayList<>(reasons)) : Collections.emptyList();
        this.latencyMs = latencyMs;
        this.flags = flags != null ? Collections.unmodifiableList(new ArrayList<>(flags)) : Collections.emptyList();
        this.traceId = traceId;
        this.imageClass = imageClass;
        this.imageConfidence = imageConfidence;
        this.imageModelVersion = imageModelVersion;
        this.evaluatedTier = resolveTier(status, evaluatedTier, this.reasons, this.flags, imageClass);
        this.violationDetails = violationDetails != null ? violationDetails : "";
        this.fallback = fallback;
        this.confidence = resolveConfidence(status, confidence, this.scores, imageConfidence);
        this.imageScores = imageScores != null ? Collections.unmodifiableMap(new LinkedHashMap<>(imageScores)) : Collections.emptyMap();
        this.ocrConfidence = ocrConfidence;
        this.ocrText = ocrText;
        this.detectedFlags = detectedFlags != null ? Collections.unmodifiableList(new ArrayList<>(detectedFlags)) : Collections.emptyList();
        this.context = context;
        this.layoutEvidence = layoutEvidence;
    }

    private static String resolveTier(EvaluationStatus status, String tier, List<String> reasons, List<String> flags, String imageClass) {
        if (status == EvaluationStatus.ACCEPT) {
            return "clean";
        }
        if (tier != null && !tier.isBlank() && !"clean".equalsIgnoreCase(tier)) {
            if ("1".equals(tier)) return "Tier 1 (Fast-Path Regex)";
            if ("2".equals(tier)) return "Tier 2 (Neural Model)";
            if ("3".equals(tier) || "image_ocr".equalsIgnoreCase(tier) || "fusion".equalsIgnoreCase(tier)) {
                return "Tier 3 (Image & OCR)";
            }
            return tier;
        }
        if (imageClass != null && !imageClass.isBlank()) {
            return "Tier 3 (Image & OCR)";
        }
        if (reasons != null) {
            for (String r : reasons) {
                if (r.contains("scam") || r.contains("abuse") || r.contains("url_shortener") || r.contains("fast_path")) {
                    return "Tier 1 (Fast-Path Regex)";
                }
                if (r.contains("ocr") || r.contains("image")) {
                    return "Tier 3 (Image & OCR)";
                }
            }
        }
        return "Tier 2 (Neural Model)";
    }

    private static double resolveConfidence(EvaluationStatus status, double explicitConfidence, Map<ModerationCategory, Double> scores, double imageConfidence) {
        if (explicitConfidence > 0.0) {
            return Math.round(explicitConfidence * 10000.0) / 10000.0;
        }
        if (status == EvaluationStatus.ACCEPT) {
            double maxScore = scores != null ? scores.values().stream().mapToDouble(Double::doubleValue).max().orElse(0.01) : 0.01;
            return Math.round((1.0 - maxScore) * 10000.0) / 10000.0;
        }
        double maxScore = scores != null ? scores.values().stream().mapToDouble(Double::doubleValue).max().orElse(0.0) : 0.0;
        if (maxScore > 0.0) {
            return Math.round(maxScore * 10000.0) / 10000.0;
        }
        if (imageConfidence > 0.0) {
            return Math.round(imageConfidence * 10000.0) / 10000.0;
        }
        return status == EvaluationStatus.REJECT ? 0.9900 : 0.8500;
    }

    public static ModerationVerdict clean(long latencyMs) {
        Map<ModerationCategory, Double> cleanScores = new LinkedHashMap<>();
        for (ModerationCategory cat : ModerationCategory.values()) {
            cleanScores.put(cat, 0.01);
        }
        return new ModerationVerdict(EvaluationStatus.ACCEPT, cleanScores, Collections.emptyList(), latencyMs, "clean", "Message is clean", false);
    }

    public static ModerationVerdict imageOnlyBypass() {
        return new ModerationVerdict(EvaluationStatus.ACCEPT, Collections.emptyMap(), Collections.emptyList(), 0, "image_unmoderated", "Image passed through (unmoderated model policy)", false);
    }

    public EvaluationStatus getStatus() {
        return status;
    }

    public boolean isBlocked() {
        return status == EvaluationStatus.REJECT;
    }

    public boolean isReview() {
        return status == EvaluationStatus.REVIEW;
    }

    public boolean isAccept() {
        return status == EvaluationStatus.ACCEPT;
    }

    public Map<ModerationCategory, Double> getScores() {
        return scores;
    }

    public List<String> getReasons() {
        return reasons;
    }

    public long getLatencyMs() {
        return latencyMs;
    }

    public String getEvaluatedTier() {
        return evaluatedTier;
    }

    public String getViolationDetails() {
        return violationDetails;
    }

    public boolean isFallback() {
        return fallback;
    }

    public List<String> getFlags() { return flags; }
    public String getTraceId() { return traceId; }
    public String getImageClass() { return imageClass; }
    public double getImageConfidence() { return imageConfidence; }
    public String getImageModelVersion() { return imageModelVersion; }
    public double getConfidence() { return confidence; }
    public Map<String, Double> getImageScores() { return imageScores; }
    public Double getOcrConfidence() { return ocrConfidence; }
    public String getOcrText() { return ocrText; }
    public List<DetectionFlag> getDetectedFlags() { return detectedFlags; }
    public String getContext() { return context; }
    public ImageLayoutEvidence getLayoutEvidence() { return layoutEvidence; }

    public String getFormattedSummary() {
        if (isAccept()) {
            return "Clean (All categories below 0.50 threshold)";
        }
        StringBuilder sb = new StringBuilder();
        if (isBlocked()) {
            sb.append("REJECTED [Block]: ");
        } else {
            sb.append("FLAGGED [Review]: ");
        }
        sb.append(violationDetails);
        return sb.toString();
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"status\":\"").append(status.name()).append("\",");
        sb.append("\"displayName\":\"").append(status.getDisplayName()).append("\",");
        sb.append("\"isBlocked\":").append(isBlocked()).append(",");
        sb.append("\"isReview\":").append(isReview()).append(",");
        sb.append("\"isAccept\":").append(isAccept()).append(",");
        sb.append("\"latencyMs\":").append(latencyMs).append(",");
        sb.append("\"tier\":\"").append(escape(evaluatedTier)).append("\",");
        sb.append("\"confidence\":").append(confidence).append(",");
        sb.append("\"violationDetails\":\"").append(escape(violationDetails)).append("\",");
        sb.append("\"fallback\":").append(fallback).append(",");
        sb.append("\"traceId\":").append(traceId == null ? "null" : "\"" + escape(traceId) + "\"").append(",");
        sb.append("\"imageClass\":").append(imageClass == null ? "null" : "\"" + escape(imageClass) + "\"").append(",");
        sb.append("\"imageConfidence\":").append(imageConfidence).append(",");
        sb.append("\"imageScores\":{");
        int visualCount = 0;
        for (Map.Entry<String, Double> entry : imageScores.entrySet()) {
            if (entry.getValue() == null || !Double.isFinite(entry.getValue())) continue;
            if (visualCount++ > 0) sb.append(',');
            sb.append('\"').append(escape(entry.getKey())).append("\":").append(entry.getValue());
        }
        sb.append("},");
        sb.append("\"ocrConfidence\":").append(ocrConfidence == null || !Double.isFinite(ocrConfidence) ? "null" : ocrConfidence).append(",");
        sb.append("\"ocrText\":").append(ocrText == null ? "null" : "\"" + escape(ocrText) + "\"").append(",");
        sb.append("\"layoutEvidence\":").append(layoutEvidence == null ? "null" : layoutEvidence.toJson()).append(",");
        sb.append("\"context\":").append(context == null ? "null" : "\"" + escape(context) + "\"").append(",");
        sb.append("\"detectedFlags\":[");
        for (int i = 0; i < detectedFlags.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(detectedFlags.get(i).toJson());
        }
        sb.append("],");
        sb.append("\"imageModelVersion\":").append(imageModelVersion == null ? "null" : "\"" + escape(imageModelVersion) + "\"").append(",");
        sb.append("\"flags\":[");
        for (int i = 0; i < flags.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append("\"").append(escape(flags.get(i))).append("\"");
        }
        sb.append("],");
        
        sb.append("\"scores\":{");
        int count = 0;
        for (Map.Entry<ModerationCategory, Double> entry : scores.entrySet()) {
            if (count++ > 0) sb.append(",");
            sb.append("\"").append(entry.getKey().getKey()).append("\":").append(entry.getValue());
        }
        sb.append("},");

        sb.append("\"reasons\":[");
        for (int i = 0; i < reasons.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append("\"").append(escape(reasons.get(i))).append("\"");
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
