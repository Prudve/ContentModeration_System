package com.conmod.chat.moderation;

import com.conmod.chat.model.ContentAttachment;
import com.conmod.chat.model.EvaluationStatus;
import com.conmod.chat.model.ModerationCategory;
import com.conmod.chat.model.ModerationVerdict;
import com.conmod.chat.moderation.Content.ContentFactory;
import com.conmod.chat.moderation.Content.ImageContent;
import com.conmod.chat.moderation.Content.TextContent;
import com.conmod.chat.moderation.ModerationRule.FastPathRule;
import com.conmod.chat.moderation.ModerationRule.ModerationContext;
import com.conmod.chat.moderation.ModerationRule.ModerationRuleFactory;
import com.conmod.chat.moderation.ModerationRule.RuleResult;
import com.conmod.chat.moderation.ScoreAggregator.MaxScoreStrategy;
import com.conmod.chat.moderation.ScoreAggregator.ModerationDecision;
import com.conmod.chat.moderation.ScoreAggregator.RuleBasedStrategy;
import com.conmod.chat.moderation.ScoreAggregator.WeightedScoreStrategy;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unit & Integration Test Suite for the Java Moderation Gateway (Core Application).
 * Verifies:
 *   1. Content Hierarchy (TextContent, ImageContent, ContentFactory)
 *   2. Chain of Responsibility (FastPath, Toxicity, ImageClass, Phishing, MemeHarassment)
 *   3. Score Aggregation Strategies (Max, Weighted, RuleBased)
 *   4. Circuit Breaker states (CLOSED, OPEN, HALF_OPEN) and safe local failover
 *   5. Thread Pool Concurrency (10+ simultaneous messages without dropping)
 *   6. Atomic Tier 1 rule hot-reloading without application restart
 */
public class ModerationGatewayTest {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    interface Body { void run() throws Exception; }

    private static void test(String name, Body body) {
        try {
            body.run();
            passed++;
            System.out.println("  [PASS] " + name);
        } catch (Throwable t) {
            failures.add(name + " -> " + t);
            System.out.println("  [FAIL] " + name + " -> " + t);
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        System.out.println("======================================================================");
        System.out.println(" Running ConMod Moderation Gateway (OOP Design) Tests");
        System.out.println("======================================================================");

        System.out.println("Domain Model & Factory Pattern");
        test("ContentFactory creates TextContent with correct properties", () -> {
            TextContent tc = ContentFactory.createText("msg-1", "alice", "bob", "Hello world!", Map.of("key", "val"));
            check("msg-1".equals(tc.getId()), "ID matches");
            check("alice".equals(tc.getAuthor()), "Author matches");
            check("bob".equals(tc.getRecipient()), "Recipient matches");
            check(tc.hasText(), "Has text");
            check(!tc.hasImage(), "No image");
            check(tc.getLength() == 12, "Length is 12");
            check("val".equals(tc.getMetadata().get("key")), "Metadata preserved");
        });

        test("ContentFactory creates ImageContent with dimensions and size", () -> {
            ImageContent ic = ContentFactory.createImage("img-1", "charlie", "general", "/uploads/img_123.png",
                    null, new byte[]{1, 2, 3, 4}, "image/png", "Sample caption", Map.of());
            check(ic.hasImage(), "Has image");
            check(ic.getFileSize() == 4, "File size 4 bytes");
            check("image/png".equals(ic.getMimeType()), "PNG mime");
            check("Sample caption".equals(ic.getCaption()), "Caption preserved");
        });

        System.out.println("Chain of Responsibility & Dynamic Hot-Reload");
        test("FastPathRule blocks hard scams and flags shorteners", () -> {
            FastPathRule rule = new FastPathRule();
            ModerationContext ctx = new ModerationContext();

            Content scam = ContentFactory.createText("alice", "claim your free iphone now!");
            RuleResult scamRes = rule.evaluate(scam, ctx);
            check(scamRes.getDecision() == ModerationDecision.REJECTED, "Scam rejected");

            Content shortener = ContentFactory.createText("bob", "check this out: https://bit.ly/xyz123");
            RuleResult shortRes = rule.evaluate(shortener, ctx);
            check(shortRes.getDecision() == ModerationDecision.FLAGGED, "Shortener flagged");

            Content clean = ContentFactory.createText("carol", "Good morning team!");
            RuleResult cleanRes = rule.evaluate(clean, ctx);
            check(cleanRes.getDecision() == ModerationDecision.APPROVED, "Clean passed");
        });

        test("FastPathRule supports atomic hot-reloading of new regex patterns", () -> {
            FastPathRule rule = new FastPathRule();
            ModerationContext ctx = new ModerationContext();

            Content text = ContentFactory.createText("dan", "Visit secret-nitw-portal.org to win credits");
            check(rule.evaluate(text, ctx).getDecision() == ModerationDecision.APPROVED, "Initially clean");

            // Hot-reload a new custom rule atomically
            rule.addPattern("(?i)\\bsecret-nitw-portal\\b", "Custom unauthorized portal pattern", ModerationDecision.REJECTED);

            check(rule.evaluate(text, ctx).getDecision() == ModerationDecision.REJECTED, "Hot-reloaded rule blocks immediately");
        });

        test("ModerationRuleFactory builds 5-stage rule chain", () -> {
            ModerationRule head = ModerationRuleFactory.createDefaultChain();
            check(head != null, "Head exists");
            check("FastPathRule".equals(head.getRuleName()), "First is FastPathRule");
            check("ToxicityRule".equals(head.getNext().getRuleName()), "Second is ToxicityRule");
            check("ImageClassRule".equals(head.getNext().getNext().getRuleName()), "Third is ImageClassRule");
            check("PhishingRule".equals(head.getNext().getNext().getNext().getRuleName()), "Fourth is PhishingRule");
            check("MemeHarassmentRule".equals(head.getNext().getNext().getNext().getNext().getRuleName()), "Fifth is MemeHarassmentRule");
        });

        System.out.println("Strategy Pattern: Score Aggregation");
        test("MaxScoreStrategy aggregates by highest rule severity", () -> {
            MaxScoreStrategy strat = new MaxScoreStrategy(0.90, 0.50);
            List<RuleResult> results = List.of(
                    RuleResult.pass("FastPathRule", 1),
                    RuleResult.flag("ToxicityRule", 0.65, "toxic", "borderline", 5)
            );
            check(strat.aggregate(results, Map.of()) == ModerationDecision.FLAGGED, "Flagged when score is 0.65");

            List<RuleResult> high = List.of(
                    RuleResult.pass("FastPathRule", 1),
                    RuleResult.reject("ToxicityRule", 0.96, "threat", "severe", 5)
            );
            check(strat.aggregate(high, Map.of()) == ModerationDecision.REJECTED, "Rejected when score is 0.96");
        });

        test("WeightedScoreStrategy calculates weighted average across rules", () -> {
            WeightedScoreStrategy strat = new WeightedScoreStrategy(0.80, 0.40);
            List<RuleResult> low = List.of(
                    RuleResult.pass("FastPathRule", 1),
                    new RuleResult("ImageClassRule", ModerationDecision.APPROVED, 0.1, "clean", "ok", 2)
            );
            check(strat.aggregate(low, Map.of()) == ModerationDecision.APPROVED, "Approved under threshold");
        });

        test("RuleBasedStrategy enforces strict priority (Reject > Flag > Approve)", () -> {
            RuleBasedStrategy strat = new RuleBasedStrategy();
            List<RuleResult> mixed = List.of(
                    RuleResult.pass("Rule1", 1),
                    RuleResult.flag("Rule2", 0.55, "c", "r", 2),
                    RuleResult.reject("Rule3", 0.99, "c", "r", 3)
            );
            check(strat.aggregate(mixed, Map.of()) == ModerationDecision.REJECTED, "Rejection wins priority");

            List<RuleResult> flagOnly = List.of(
                    RuleResult.pass("Rule1", 1),
                    RuleResult.flag("Rule2", 0.55, "c", "r", 2)
            );
            check(strat.aggregate(flagOnly, Map.of()) == ModerationDecision.FLAGGED, "Flag wins over pass");
        });

        System.out.println("Circuit Breaker & Fallback Resilience");
        test("CircuitBreaker trips to OPEN after consecutive failures and falls back safely", () -> {
            CircuitBreaker cb = new CircuitBreaker("TestBreaker", 3, 1000L);
            check(cb.getState() == CircuitBreaker.State.CLOSED, "Initially CLOSED");

            cb.recordFailure(new RuntimeException("fail 1"));
            cb.recordFailure(new RuntimeException("fail 2"));
            check(cb.getState() == CircuitBreaker.State.CLOSED, "Still CLOSED after 2 fails");

            cb.recordFailure(new RuntimeException("fail 3"));
            check(cb.getState() == CircuitBreaker.State.OPEN, "Tripped to OPEN after 3 fails");
            check(!cb.isCallPermitted(), "Network calls refused in OPEN state");

            // Execute through circuit breaker with fallback
            String res = cb.executeWithFallback(
                    () -> "network-response",
                    () -> "local-fallback"
            );
            check("local-fallback".equals(res), "Bypassed network and executed fallback directly");
        });

        test("Safe failover: unscanned images are routed to Review queue during outages", () -> {
            LocalRuleEngineFallback fallback = new LocalRuleEngineFallback();
            ContentAttachment imageAtt = new ContentAttachment("att-1", "pic.jpg", "/uploads/img_test.jpg", "image/jpeg", 1024);

            // Outage simulation: Python fails, fallback is invoked for image
            PythonInferenceAdapter adapter = new PythonInferenceAdapter(
                    (text, att) -> { throw new RuntimeException("Python offline"); },
                    fallback,
                    new CircuitBreaker("TestBreaker", 1, 1000L)
            );

            ImageContent imgContent = ContentFactory.createImage("alice", "/uploads/img_test.jpg", null, null, "look at this");
            ModerationVerdict verdict = adapter.executeInference(imgContent);

            check(verdict.getStatus() == EvaluationStatus.REVIEW, "Never auto-approves unscanned image during outage");
            check(verdict.isReview(), "Marked as under review");
        });

        System.out.println("Gateway Singleton & Concurrency Verification");
        test("ModerationGateway handles 15 simultaneous concurrent messages without dropping", () -> {
            ModerationGateway gateway = ModerationGateway.getInstance();
            int concurrentCount = 15;
            ExecutorService testPool = Executors.newFixedThreadPool(concurrentCount);
            CountDownLatch startGate = new CountDownLatch(1);
            CountDownLatch doneGate = new CountDownLatch(concurrentCount);
            AtomicInteger successCount = new AtomicInteger(0);

            for (int i = 0; i < concurrentCount; i++) {
                final int idx = i;
                testPool.submit(() -> {
                    try {
                        startGate.await();
                        Content c = ContentFactory.createText("user-" + idx, "Concurrency test message " + idx);
                        ModerationVerdict v = gateway.moderate(c);
                        if (v != null) {
                            successCount.incrementAndGet();
                        }
                    } catch (Exception ignored) {
                    } finally {
                        doneGate.countDown();
                    }
                });
            }

            startGate.countDown();
            boolean finished = doneGate.await(5, TimeUnit.SECONDS);
            testPool.shutdown();

            check(finished, "All concurrent tasks completed within timeout");
            check(successCount.get() == concurrentCount, "All 15 messages processed without dropping: " + successCount.get());
        });

        System.out.println("\n----------------------------------------------------------------------");
        System.out.println("Moderation Gateway Tests: " + passed + " passed, " + failures.size() + " failed");
        if (!failures.isEmpty()) {
            System.err.println("Failures:");
            for (String f : failures) System.err.println("  " + f);
            System.exit(1);
        }
    }
}
