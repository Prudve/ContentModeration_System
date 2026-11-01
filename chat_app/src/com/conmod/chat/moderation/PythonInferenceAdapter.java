package com.conmod.chat.moderation;

import com.conmod.chat.model.ContentAttachment;
import com.conmod.chat.model.EvaluationStatus;
import com.conmod.chat.model.ModerationVerdict;
import com.conmod.chat.moderation.Content.ImageContent;

import java.util.List;

/**
 * Adapter Pattern.
 * Adapts between domain Content models (TextContent, ImageContent) and the
 * low-level HTTP/REST PythonPipelineClient / LocalRuleEngineFallback.
 */
public class PythonInferenceAdapter {

    private final IModerationService pythonClient;
    private final LocalRuleEngineFallback fallbackEngine;
    private final CircuitBreaker circuitBreaker;

    public PythonInferenceAdapter(IModerationService pythonClient, LocalRuleEngineFallback fallbackEngine, CircuitBreaker circuitBreaker) {
        this.pythonClient = pythonClient != null ? pythonClient : new PythonPipelineClient();
        this.fallbackEngine = fallbackEngine != null ? fallbackEngine : new LocalRuleEngineFallback();
        this.circuitBreaker = circuitBreaker != null ? circuitBreaker : new CircuitBreaker();
    }

    public PythonInferenceAdapter() {
        this(new PythonPipelineClient(), new LocalRuleEngineFallback(), new CircuitBreaker());
    }

    public ModerationVerdict executeInference(Content content) {
        String text = content.getSearchableText();
        ContentAttachment attachment = null;

        if (content.hasImage() && content instanceof ImageContent) {
            ImageContent img = (ImageContent) content;
            attachment = new ContentAttachment("att-" + System.currentTimeMillis(), "upload", img.getUrl(), img.getMimeType(), img.getFileSize());
        }

        final ContentAttachment finalAttachment = attachment;

        return circuitBreaker.executeWithFallback(
                () -> pythonClient.moderate(text, finalAttachment),
                () -> {
                    ModerationVerdict fallback = fallbackEngine.moderate(text, finalAttachment);
                    // Never automatically approve unscanned images during an outage
                    if (finalAttachment != null && fallback.isAccept()) {
                        return new ModerationVerdict(
                                EvaluationStatus.REVIEW,
                                fallback.getScores(),
                                List.of("image_inference_unavailable", "circuit_breaker_active"),
                                fallback.getLatencyMs(),
                                "fallback_engine",
                                "Inference unavailable; image routed to human review",
                                true
                        );
                    }
                    return fallback;
                }
        );
    }

    public CircuitBreaker getCircuitBreaker() {
        return circuitBreaker;
    }
}
