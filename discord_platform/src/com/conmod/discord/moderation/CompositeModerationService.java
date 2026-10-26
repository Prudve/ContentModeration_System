package com.conmod.discord.moderation;

import com.conmod.discord.model.ContentAttachment;
import com.conmod.discord.model.ModerationVerdict;

/**
 * Composite moderation service that prioritizes the live Python ML pipeline,
 * and seamlessly fails over to the local rule engine if Python is unavailable.
 */
public class CompositeModerationService implements IModerationService {
    private final PythonPipelineClient pythonClient;
    private final LocalRuleEngineFallback fallbackEngine;
    private boolean pythonAvailable = true;

    public CompositeModerationService(PythonPipelineClient pythonClient, LocalRuleEngineFallback fallbackEngine) {
        this.pythonClient = pythonClient;
        this.fallbackEngine = fallbackEngine;
    }

    public CompositeModerationService() {
        this(new PythonPipelineClient(), new LocalRuleEngineFallback());
    }

    @Override
    public ModerationVerdict moderate(String text, ContentAttachment attachment) {
        try {
            ModerationVerdict verdict = pythonClient.moderate(text, attachment);
            pythonAvailable = true;
            return verdict;
        } catch (Exception e) {
            if (pythonAvailable) {
                System.err.println("[ConMod Moderation] Notice: Python service unreachable (" + e.getMessage() + "). Using local fallback engine.");
                pythonAvailable = false;
            }
            return fallbackEngine.moderate(text, attachment);
        }
    }

    public boolean isPythonAvailable() {
        return pythonAvailable;
    }
}
