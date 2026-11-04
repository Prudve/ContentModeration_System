package com.conmod.chat.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A triggered Python pipeline signal with its evidence and recommended action. */
public final class DetectionFlag {
    private final String source;
    private final String category;
    private final String action;
    private final Double score;
    private final List<String> matchedPhrases;

    public DetectionFlag(String source, String category, String action, Double score, List<String> matchedPhrases) {
        this.source = source;
        this.category = category;
        this.action = action;
        this.score = score;
        this.matchedPhrases = matchedPhrases == null ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(matchedPhrases));
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"source\":").append(jsonString(source)).append(',');
        sb.append("\"category\":").append(jsonString(category)).append(',');
        sb.append("\"action\":").append(jsonString(action)).append(',');
        sb.append("\"score\":").append(score == null || !Double.isFinite(score) ? "null" : score).append(',');
        sb.append("\"matchedPhrases\":[");
        for (int i = 0; i < matchedPhrases.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(jsonString(matchedPhrases.get(i)));
        }
        return sb.append("]}").toString();
    }

    private static String jsonString(String s) {
        if (s == null) return "null";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
    }
}
