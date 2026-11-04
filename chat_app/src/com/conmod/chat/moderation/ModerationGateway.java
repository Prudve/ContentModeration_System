package com.conmod.chat.moderation;

import com.conmod.chat.model.ContentAttachment;
import com.conmod.chat.model.EvaluationStatus;
import com.conmod.chat.model.ModerationVerdict;
import com.conmod.chat.moderation.Content.ContentFactory;
import com.conmod.chat.moderation.ModerationObserver.FeedbackLogObserver;
import com.conmod.chat.moderation.ModerationObserver.ModerationEvent;
import com.conmod.chat.moderation.ModerationObserver.ModerationEventSubject;
import com.conmod.chat.moderation.ModerationRule.BaseModerationRule;
import com.conmod.chat.moderation.ModerationRule.FastPathRule;
import com.conmod.chat.moderation.ModerationRule.ModerationContext;
import com.conmod.chat.moderation.ModerationRule.ModerationRuleFactory;
import com.conmod.chat.moderation.ModerationRule.RuleResult;
import com.conmod.chat.moderation.ScoreAggregator.ModerationDecision;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Singleton Pattern: ModerationGateway (Core Application Gateway).
 *
 * Coordinates:
 *   1. Chain of Responsibility: FastPathRule -> ToxicityRule -> ImageClassRule -> PhishingRule -> MemeHarassmentRule
 *   2. Strategy Pattern: ScoreAggregator (Max, Weighted, RuleBased)
 *   3. Adapter Pattern: PythonInferenceAdapter (REST client + Local fallback)
 *   4. Circuit Breaker: 800ms text / 4s image timeouts with safe review failover
 *   5. Observer Pattern: ModerationEventSubject + Retraining Feedback Logger
 *   6. Concurrency: Bounded pool of worker threads handling 10+ concurrent messages without dropping
 */
public final class ModerationGateway implements IModerationService {

    private static volatile ModerationGateway instance;

    // Bounded Thread Pool for Concurrency (Handles >= 10 simultaneous messages without dropping)
    private final ThreadPoolExecutor workerPool;

    // Orchestrated Components
    private final ModerationRule ruleChainHead;
    private final FastPathRule fastPathRule;
    private final ScoreAggregator scoreAggregator;
    private final CircuitBreaker circuitBreaker;
    private final PythonInferenceAdapter inferenceAdapter;
    private final ModerationEventSubject eventSubject;

    private ModerationGateway(Path dataDir) {
        // Bounded worker thread pool: 10 core threads, 20 max threads, bounded queue of 250 tasks
        AtomicInteger threadId = new AtomicInteger(1);
        this.workerPool = new ThreadPoolExecutor(
                10,
                20,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(250),
                r -> new Thread(r, "ConMod-Worker-" + threadId.getAndIncrement()),
                new ThreadPoolExecutor.CallerRunsPolicy() // Never drops items under heavy load
        );

        this.fastPathRule = new FastPathRule();
        this.ruleChainHead = buildConfiguredChain(this.fastPathRule);
        this.scoreAggregator = new ScoreAggregator();
        this.circuitBreaker = new CircuitBreaker("ConModCircuitBreaker", 3, 10_000L);
        this.inferenceAdapter = new PythonInferenceAdapter(
                new PythonPipelineClient(),
                new LocalRuleEngineFallback(),
                this.circuitBreaker
        );

        this.eventSubject = new ModerationEventSubject();
        Path feedbackPath = (dataDir != null)
                ? dataDir.resolve("feedback_retrain.jsonl")
                : Paths.get("chat_app", "data", "feedback_retrain.jsonl");
        this.eventSubject.registerObserver(new FeedbackLogObserver(feedbackPath));
    }

    private static ModerationRule buildConfiguredChain(FastPathRule fastPath) {
        ModerationRule toxicity = new ModerationRule.ToxicityRule();
        ModerationRule imageClass = new ModerationRule.ImageClassRule();
        ModerationRule phishing = new ModerationRule.PhishingRule();
        ModerationRule memeHarassment = new ModerationRule.MemeHarassmentRule();

        fastPath.setNext(toxicity);
        toxicity.setNext(imageClass);
        imageClass.setNext(phishing);
        phishing.setNext(memeHarassment);

        return fastPath;
    }

    public static ModerationGateway getInstance(Path dataDir) {
        if (instance == null) {
            synchronized (ModerationGateway.class) {
                if (instance == null) {
                    instance = new ModerationGateway(dataDir);
                }
            }
        }
        return instance;
    }

    public static ModerationGateway getInstance() {
        return getInstance(null);
    }

    /**
     * Synchronous moderation of a Content object.
     */
    public ModerationVerdict moderate(Content content) {
        long startTime = System.currentTimeMillis();

        // 1. Obtain inference context via adapter & circuit breaker
        ModerationVerdict inferenceVerdict = inferenceAdapter.executeInference(content);
        ModerationContext context = new ModerationContext(inferenceVerdict);

        // 2. Pass through configurable Chain of Responsibility
        List<RuleResult> ruleResults = new ArrayList<>();
        if (ruleChainHead instanceof BaseModerationRule) {
            ((BaseModerationRule) ruleChainHead).processChain(content, context, ruleResults);
        } else {
            RuleResult res = ruleChainHead.evaluate(content, context);
            if (res != null) ruleResults.add(res);
        }

        // 3. Aggregate rule results via Strategy Pattern
        ModerationDecision decision = scoreAggregator.aggregate(ruleResults, Map.of());
        EvaluationStatus status = decision.toEvaluationStatus();
        // Java rules can strengthen the Python result, but must never silently
        // downgrade a Python review/block signal to allow.
        if (inferenceVerdict != null) {
            if (inferenceVerdict.isBlocked()) status = EvaluationStatus.REJECT;
            else if (inferenceVerdict.isReview() && status == EvaluationStatus.ACCEPT) {
                status = EvaluationStatus.REVIEW;
            }
        }

        long latencyMs = System.currentTimeMillis() - startTime;

        // 4. Construct final ModerationVerdict
        List<String> combinedReasons = new ArrayList<>();
        if (inferenceVerdict != null && inferenceVerdict.getReasons() != null) {
            combinedReasons.addAll(inferenceVerdict.getReasons());
        }
        for (RuleResult rr : ruleResults) {
            if (rr.getDecision() != ModerationDecision.APPROVED && !combinedReasons.contains(rr.getReason())) {
                combinedReasons.add(rr.getReason());
            }
        }

        ModerationVerdict finalVerdict = new ModerationVerdict(
                status,
                inferenceVerdict != null ? inferenceVerdict.getScores() : Collections.emptyMap(),
                combinedReasons,
                latencyMs,
                "rule_chain",
                "Evaluated by ConMod Gateway Rule Chain (" + scoreAggregator.getStrategy().getName() + ")",
                inferenceVerdict != null && inferenceVerdict.isFallback(),
                inferenceVerdict != null ? inferenceVerdict.getFlags() : Collections.emptyList(),
                inferenceVerdict != null ? inferenceVerdict.getTraceId() : null,
                inferenceVerdict != null ? inferenceVerdict.getImageClass() : null,
                inferenceVerdict != null ? inferenceVerdict.getImageConfidence() : 0.0,
                inferenceVerdict != null ? inferenceVerdict.getImageModelVersion() : null,
                inferenceVerdict != null ? inferenceVerdict.getConfidence() : 0.0,
                inferenceVerdict != null ? inferenceVerdict.getImageScores() : Collections.emptyMap(),
                inferenceVerdict != null ? inferenceVerdict.getOcrConfidence() : null,
                inferenceVerdict != null ? inferenceVerdict.getOcrText() : null,
                inferenceVerdict != null ? inferenceVerdict.getDetectedFlags() : Collections.emptyList(),
                inferenceVerdict != null ? inferenceVerdict.getContext() : null,
                inferenceVerdict != null ? inferenceVerdict.getLayoutEvidence() : null
        );

        // 5. Notify Observers (Audit & Retraining Feedback)
        eventSubject.notifyObservers(new ModerationEvent(
                content,
                ruleResults,
                decision,
                latencyMs,
                circuitBreaker.getState()
        ));

        return finalVerdict;
    }

    /**
     * Asynchronous moderation running on the bounded worker pool.
     */
    public CompletableFuture<ModerationVerdict> moderateAsync(Content content) {
        return CompletableFuture.supplyAsync(() -> moderate(content), workerPool);
    }

    /**
     * Implementation of IModerationService interface for drop-in compatibility.
     */
    @Override
    public ModerationVerdict moderate(String text, ContentAttachment attachment) {
        Content content;
        if (attachment != null && attachment.isImage()) {
            content = ContentFactory.createImage("caller", attachment.getUrl(), null, null, text);
        } else {
            content = ContentFactory.createText("caller", text);
        }
        return moderate(content);
    }

    // Accessors for Administration, Hot-Reload, and Metrics
    public FastPathRule getFastPathRule() { return fastPathRule; }
    public ScoreAggregator getScoreAggregator() { return scoreAggregator; }
    public CircuitBreaker getCircuitBreaker() { return circuitBreaker; }
    public ModerationEventSubject getEventSubject() { return eventSubject; }
    public ThreadPoolExecutor getWorkerPool() { return workerPool; }
    public ModerationRule getRuleChainHead() { return ruleChainHead; }
}
