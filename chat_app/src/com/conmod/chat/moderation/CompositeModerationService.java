package com.conmod.chat.moderation;

import com.conmod.chat.model.ContentAttachment;
import com.conmod.chat.model.ModerationVerdict;
import com.conmod.chat.model.EvaluationStatus;
import java.util.List;

/**
 * Composite moderation service that prioritizes the live Python ML pipeline,
 * and seamlessly fails over to the local rule engine if Python is unavailable.
 */
public class CompositeModerationService implements IModerationService {
    private final PythonPipelineClient pythonClient;
    private final LocalRuleEngineFallback fallbackEngine;
    private boolean pythonAvailable = true;

    private final boolean useGateway;

    public CompositeModerationService(PythonPipelineClient pythonClient, LocalRuleEngineFallback fallbackEngine) {
        this.pythonClient = pythonClient;
        this.fallbackEngine = fallbackEngine;
        this.useGateway = false;
    }

    public CompositeModerationService() {
        this.pythonClient = null;
        this.fallbackEngine = null;
        this.useGateway = true;
    }

    @Override
    public ModerationVerdict moderate(String text, ContentAttachment attachment) {
        if (useGateway) {
            return ModerationGateway.getInstance().moderate(text, attachment);
        }
        try {
            ModerationVerdict verdict = pythonClient.moderate(text, attachment);
            pythonAvailable = true;
            return verdict;
        } catch (Exception e) {
            if (pythonAvailable) {
                System.err.println("[ConMod Moderation] Notice: Python service unreachable (" + e.getMessage() + "). Using local fallback engine.");
                pythonAvailable = false;
            }
            ModerationVerdict fallback = fallbackEngine.moderate(text, attachment);
            // Never automatically approve unscanned images during a Python outage.
            if (attachment != null && fallback.isAccept()) {
                return new ModerationVerdict(EvaluationStatus.REVIEW,
                        fallback.getScores(), List.of("image_inference_unavailable"),
                        fallback.getLatencyMs(), "fallback_engine",
                        "Image moderation unavailable; human review required", true);
            }
            return fallback;
        }
    }

    public boolean isPythonAvailable() {
        return pythonAvailable;
    }

    public void setActiveContext(String context) {
        if (pythonClient != null) {
            pythonClient.setActiveContext(context);
        }
        if (fallbackEngine != null) {
            fallbackEngine.setActiveContext(context);
        }
    }

    public String getActiveContext() {
        if (pythonClient != null) {
            return pythonClient.getActiveContext();
        }
        if (fallbackEngine != null) {
            return fallbackEngine.getActiveContext();
        }
        return "standard";
    }
}
