package com.conmod.discord.moderation;

import com.conmod.discord.model.ContentAttachment;
import com.conmod.discord.model.EvaluationStatus;
import com.conmod.discord.model.ModerationCategory;
import com.conmod.discord.model.ModerationVerdict;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Moderation client that communicates directly with the Python ConMod FastAPI server.
 * Evaluates the returned semantic scores against the policy matrix thresholds.
 */
public class PythonPipelineClient implements IModerationService {
    private final String endpointUrl;
    private final HttpClient httpClient;

    public PythonPipelineClient(String endpointUrl) {
        this.endpointUrl = endpointUrl;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(4))
                .build();
    }

    public PythonPipelineClient() {
        this("http://127.0.0.1:8000/api/moderate");
    }

    @Override
    public ModerationVerdict moderate(String text, ContentAttachment attachment) {
        long startTime = System.currentTimeMillis();

        // Policy rule: "There is no model to moderate image model so for now keep it as any image can be posted"
        boolean hasText = text != null && !text.trim().isEmpty();
        boolean hasAttachment = attachment != null;

        if (!hasText && hasAttachment) {
            return ModerationVerdict.imageOnlyBypass();
        }

        String safeText = hasText ? text.trim() : "";
        if (safeText.isEmpty()) {
            return ModerationVerdict.clean(0);
        }

        try {
            String jsonPayload = "{\"text\":\"" + escapeJson(safeText) + "\"}";
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpointUrl))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(8))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            long latencyMs = System.currentTimeMillis() - startTime;

            if (response.statusCode() == 200) {
                return parsePythonResponse(response.body(), latencyMs);
            } else {
                throw new RuntimeException("Python moderation server returned HTTP " + response.statusCode());
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to connect to Python moderation service at " + endpointUrl + ": " + e.getMessage(), e);
        }
    }

    /**
     * Parses the FastAPI JSON response and evaluates category thresholds.
     */
    private ModerationVerdict parsePythonResponse(String json, long latencyMs) {
        Map<ModerationCategory, Double> scores = new LinkedHashMap<>();
        List<String> reasons = new ArrayList<>();
        String tier = "tier2";

        // Extract scores for toxic, threat, insult, identity_hate
        for (ModerationCategory cat : ModerationCategory.values()) {
            double score = extractScore(json, cat.getKey());
            scores.put(cat, score);
        }

        // Check if Tier 1 hit
        if (json.contains("\"tier\": 1") || json.contains("\"tier\":1")) {
            tier = "tier1";
        }

        // Extract reasons array if present
        Pattern reasonPattern = Pattern.compile("\"reasons\"\\s*:\\s*\\[(.*?)\\]");
        Matcher reasonMatcher = reasonPattern.matcher(json);
        if (reasonMatcher.find()) {
            String reasonsGroup = reasonMatcher.group(1);
            Matcher rItemMatcher = Pattern.compile("\"([^\"]+)\"").matcher(reasonsGroup);
            while (rItemMatcher.find()) {
                reasons.add(rItemMatcher.group(1));
            }
        }

        // Evaluate according to calibrated table thresholds:
        // Category       | Accept      | Moderator review    | Reject (block)
        // Toxic          | Below 0.50  | 0.50 to below 0.99  | 0.99 and above
        // Threat         | Below 0.50  | 0.50 to below 0.950 | 0.950 and above
        // Insult         | Below 0.50  | 0.50 to below 0.944 | 0.944 and above
        // Identity hate  | Below 0.50  | 0.50 to below 0.950 | 0.950 and above
        EvaluationStatus verdictStatus = EvaluationStatus.ACCEPT;
        List<String> violations = new ArrayList<>();

        // If tier 1 caught a hard violation (e.g. scam / phishing / severe abuse)
        if ("tier1".equals(tier) && !reasons.isEmpty()) {
            verdictStatus = EvaluationStatus.REJECT;
            violations.add("Tier 1 Fast-Path Rule Triggered: " + String.join(", ", reasons));
        } else {
            // Check Reject (Block) thresholds first
            for (Map.Entry<ModerationCategory, Double> entry : scores.entrySet()) {
                ModerationCategory cat = entry.getKey();
                double score = entry.getValue();
                if (score >= cat.getRejectThreshold()) {
                    verdictStatus = EvaluationStatus.REJECT;
                    violations.add(String.format("%s: %.4f >= %.4f (Block Threshold)", 
                            cat.getDisplayName(), score, cat.getRejectThreshold()));
                }
            }

            // If not blocked, check Review (Flag) thresholds
            if (verdictStatus != EvaluationStatus.REJECT) {
                for (Map.Entry<ModerationCategory, Double> entry : scores.entrySet()) {
                    ModerationCategory cat = entry.getKey();
                    double score = entry.getValue();
                    if (score >= cat.getReviewThreshold()) {
                        verdictStatus = EvaluationStatus.REVIEW;
                        violations.add(String.format("%s: %.4f in [%.2f, %.4f) (Review Threshold)", 
                                cat.getDisplayName(), score, cat.getReviewThreshold(), cat.getRejectThreshold()));
                    }
                }
            }
        }

        String violationDetails = violations.isEmpty() 
                ? "All category scores below 0.50 acceptance threshold." 
                : String.join("; ", violations);

        return new ModerationVerdict(verdictStatus, scores, reasons, latencyMs, tier, violationDetails, false);
    }

    private double extractScore(String json, String key) {
        Pattern pattern = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*([0-9]*\\.?[0-9]+)");
        Matcher matcher = pattern.matcher(json);
        if (matcher.find()) {
            try {
                return Double.parseDouble(matcher.group(1));
            } catch (NumberFormatException ignored) {}
        }
        return 0.01;
    }

    private String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
