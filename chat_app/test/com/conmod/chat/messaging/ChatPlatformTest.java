package com.conmod.chat.messaging;

import com.conmod.chat.messaging.ChatMessages.*;
import com.conmod.chat.messaging.ChatModeration.*;

import com.conmod.chat.auth.UserAccounts.Account;
import com.conmod.chat.auth.UserAccounts.AccountRepository;
import com.conmod.chat.auth.LoginSystem.AuthException;
import com.conmod.chat.auth.LoginSystem.AuthService;
import com.conmod.chat.auth.UserAccounts.PasswordHasher;
import com.conmod.chat.auth.UserAccounts.Portal;
import com.conmod.chat.auth.UserAccounts.Role;
import com.conmod.chat.auth.LoginSystem.Session;
import com.conmod.chat.model.EvaluationStatus;
import com.conmod.chat.model.ModerationCategory;
import com.conmod.chat.model.ModerationVerdict;
import com.conmod.chat.moderation.IModerationService;
import com.conmod.chat.service.EventBroadcaster;
import com.conmod.chat.service.GuildManager;
import com.conmod.chat.service.MessageService;
import com.conmod.chat.util.WebHelpers.AuditTrail;
import com.conmod.chat.util.WebHelpers.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Unit tests for Chat platform moderation features (U1, U2, U4/U11 Chat side, U5, U6).
 * No JUnit needed: double-click chat_app/test.sh in the repo root.
 *
 * How to read a test: each test("name", () -> {...}) builds a fresh Chat in memory (Fixture),
 * does one thing, and check(...) / expect(...) say what must be true. A stub moderation service
 * (StubModeration) lets each test choose ACCEPT, REVIEW, REJECT or a crash.
 *
 * Owner: Engineering Team.
 */
public class ChatPlatformTest {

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

    private static <T extends Throwable> T expect(Class<T> type, Body body) throws Exception {
        try {
            body.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) return type.cast(t);
            throw new AssertionError("Expected " + type.getSimpleName() + " but got " + t);
        }
        throw new AssertionError("Expected " + type.getSimpleName() + " but nothing was thrown");
    }

    /** Moderation stub whose verdict the test controls. */
    static final class StubModeration implements IModerationService {
        EvaluationStatus next = EvaluationStatus.ACCEPT;
        boolean fail = false;

        @Override
        public ModerationVerdict moderate(String text, com.conmod.chat.model.ContentAttachment a) {
            if (fail) throw new RuntimeException("python down");
            Map<ModerationCategory, Double> s = new LinkedHashMap<>();
            for (ModerationCategory c : ModerationCategory.values()) s.put(c, 0.01);
            if (next == EvaluationStatus.REVIEW) s.put(ModerationCategory.INSULT, 0.7);
            if (next == EvaluationStatus.REJECT) s.put(ModerationCategory.THREAT, 0.97);
            return new ModerationVerdict(next, s, new ArrayList<>(), 1, "tier2", "Insult: 0.7000 secret details", false);
        }
    }

    /** Fresh in-memory system for each scenario. */
    static final class Fixture {
        final StubModeration stub = new StubModeration();
        final GuildManager guild = new GuildManager();
        final EventBroadcaster events = new EventBroadcaster();
        final MessageService messages = new MessageService(guild, stub, events);
        final ChatPlatform module;
        final Account alice, bob, mod, mod2, admin;

        Fixture() throws Exception {
            Path uploads = Files.createTempDirectory("conmod-test-uploads");
            module = new ChatPlatform(guild, messages, events, null, uploads, true);
            AccountRepository repo = module.auth().getAccounts();
            alice = repo.findByUsername("alice").orElseThrow();
            bob = repo.findByUsername("bob").orElseThrow();
            mod = repo.findByUsername("mod_alex").orElseThrow();
            mod2 = repo.findByUsername("mod_sam").orElseThrow();
            admin = repo.findByUsername("admin").orElseThrow();
        }

        String send(Account who, String text) {
            return module.sendMessages().send(who, "ch-general", text, null, null);
        }

        String id(String json) {
            return Json.str(Json.parseObject(json), "trackedId");
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Chat Platform Integration & Unit Tests");

        // ------------------------------------------------------------- U1
        System.out.println("U1 Login");
        test("password hash verifies and rejects", () -> {
            String h = PasswordHasher.hash("Secret123".toCharArray());
            check(PasswordHasher.verify("Secret123".toCharArray(), h), "correct password");
            check(!PasswordHasher.verify("Secret124".toCharArray(), h), "wrong password");
            check(!h.contains("Secret123"), "hash must not contain the password");
        });
        test("login succeeds with right role, fails with wrong role", () -> {
            AuthService auth = new AuthService(new AccountRepository(null), new AuditTrail(null));
            Session s = auth.login("alice", "Alice#2026".toCharArray(), Role.USER, Portal.CHAT, "t");
            check(auth.findSession(s.getToken()).isPresent(), "session stored");
            AuthException e = expect(AuthException.class, () ->
                    auth.login("bob", "Bob#2026x".toCharArray(), Role.ADMIN, Portal.CHAT, "t"));
            check(e.getReason() == AuthException.Reason.INVALID_CREDENTIALS, "role mismatch is a failure");
        });
        test("three failures lock for five minutes, then unlock", () -> {
            AtomicLong now = new AtomicLong(1_000_000);
            AuthService auth = new AuthService(new AccountRepository(null), new AuditTrail(null), now::get);
            expect(AuthException.class, () -> auth.login("bob", "x".toCharArray(), Role.USER, Portal.CHAT, "t"));
            expect(AuthException.class, () -> auth.login("bob", "x".toCharArray(), Role.USER, Portal.CHAT, "t"));
            AuthException third = expect(AuthException.class, () -> auth.login("bob", "x".toCharArray(), Role.USER, Portal.CHAT, "t"));
            check(third.getReason() == AuthException.Reason.ACCOUNT_LOCKED, "locked on 3rd");
            AuthException stillLocked = expect(AuthException.class, () ->
                    auth.login("bob", "Bob#2026x".toCharArray(), Role.USER, Portal.CHAT, "t"));
            check(stillLocked.getReason() == AuthException.Reason.ACCOUNT_LOCKED, "right password still locked");
            now.addAndGet(AuthService.LOCK_DURATION_MS + 1);
            check(auth.login("bob", "Bob#2026x".toCharArray(), Role.USER, Portal.CHAT, "t") != null, "unlocked after 5 min");
        });
        test("User cannot open the staff portal", () -> {
            AuthService auth = new AuthService(new AccountRepository(null), new AuditTrail(null));
            AuthException e = expect(AuthException.class, () ->
                    auth.login("alice", "Alice#2026".toCharArray(), Role.USER, Portal.STAFF, "t"));
            check(e.getReason() == AuthException.Reason.PORTAL_DENIED, "denied");
            check(auth.login("mod_alex", "Mod#2026x".toCharArray(), Role.MODERATOR, Portal.STAFF, "t") != null, "mod allowed");
        });
        test("change password enforces policy and works", () -> {
            AuthService auth = new AuthService(new AccountRepository(null), new AuditTrail(null));
            expect(AuthException.class, () -> auth.changePassword("alice", "Alice#2026".toCharArray(), "short".toCharArray(), null));
            expect(AuthException.class, () -> auth.changePassword("alice", "wrong".toCharArray(), "Better#2027".toCharArray(), null));
            auth.changePassword("alice", "Alice#2026".toCharArray(), "Better#2027".toCharArray(), null);
            check(auth.login("alice", "Better#2027".toCharArray(), Role.USER, Portal.CHAT, "t") != null, "new password works");
        });
        test("logout ends the session", () -> {
            AuthService auth = new AuthService(new AccountRepository(null), new AuditTrail(null));
            Session s = auth.login("alice", "Alice#2026".toCharArray(), Role.USER, Portal.CHAT, "t");
            auth.logout(s.getToken());
            check(auth.findSession(s.getToken()).isEmpty(), "session gone");
        });

        // ------------------------------------------------------------- U2
        System.out.println("U2 Send Message");
        test("accepted message is Delivered", () -> {
            Fixture f = new Fixture();
            String r = f.send(f.alice, "hello");
            check(r.contains("\"deliveryState\":\"DELIVERED\""), r);
            check(r.contains("\"username\":\"Alice\""), "author comes from the account");
        });
        test("review verdict is Pending Review and hides scores", () -> {
            Fixture f = new Fixture();
            f.stub.next = EvaluationStatus.REVIEW;
            String r = f.send(f.alice, "borderline");
            check(r.contains("\"deliveryState\":\"PENDING_REVIEW\""), r);
            check(!r.contains("secret details") && !r.contains("0.7"), "no model details for the user");
        });
        test("blocked records retain internal verdict for staff only", () -> {
            Fixture f = new Fixture();
            f.stub.next = EvaluationStatus.REJECT;
            String r = f.send(f.alice, "bad text");
            check(!r.contains("Insult: 0.7000 secret details"), "public response must be safe");
            check(f.module.records().forState(DeliveryState.BLOCKED).size() == 1, "staff can list blocked");
            MessageRecord record = f.module.records().forState(DeliveryState.BLOCKED).get(0);
            check(record.getModerationVerdict() != null, "verdict preserved");
            check(record.toStaffJson().contains("\"verdict\""), "staff JSON has verdict");
            check(record.toStaffJson().contains("Insult: 0.7000 secret details"), "staff gets exact rule detail");
            check(!record.toJson().contains("Insult: 0.7000 secret details"), "sender JSON omits internal details");
        });
        test("reject verdict is Blocked and not in the channel", () -> {
            Fixture f = new Fixture();
            f.stub.next = EvaluationStatus.REJECT;
            String id = f.id(f.send(f.alice, "threat"));
            check(f.module.records().require(id).getState() == DeliveryState.BLOCKED, "blocked");
            check(f.guild.getChannel("ch-general").findMessage(id) == null, "not visible");
        });
        test("moderation failure is held for review, never delivered", () -> {
            Fixture f = new Fixture();
            f.stub.fail = true;
            String r = f.send(f.alice, "anything");
            check(r.contains("PENDING_REVIEW"), r);
            check(f.messages.getQueueService().getPendingCount() == 1, "queued for a moderator");
        });
        test("empty, too long and audit-channel messages are rejected", () -> {
            Fixture f = new Fixture();
            expect(ChatException.class, () -> f.send(f.alice, "   "));
            expect(ChatException.class, () -> f.send(f.alice, "x".repeat(2001)));
            expect(ChatException.class, () -> f.module.sendMessages().send(f.alice, "ch-logs", "hi", null, null));
        });
        test("image upload checks content, size and owner", () -> {
            Fixture f = new Fixture();
            byte[] png = Files.readAllBytes(Files.writeString(Files.createTempFile("x", ".txt"), "not an image"));
            expect(ChatException.class, () -> f.module.uploads().store(png, "a.png", f.alice.getId()));
            expect(ChatException.class, () -> f.module.uploads().store(new byte[(int) ImageUploadService.MAX_BYTES + 1], "b.png", f.alice.getId()));
            check("image/png".equals(ImageUploadService.detectImageType(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10})), "png magic");
            check("image/jpeg".equals(ImageUploadService.detectImageType(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0})), "jpeg magic");
            expect(ChatException.class, () -> f.module.uploads().resolveForSend("att-unknown", f.bob.getId()));
        });
        test("mute and rate limit stop sending", () -> {
            Fixture f = new Fixture();
            f.module.restrictions().mute(f.bob.getId(), 15, "mod_alex", "spam");
            ChatException e = expect(ChatException.class, () -> f.send(f.bob, "hi"));
            check(e.getHttpStatus() == 429 && "MUTED".equals(e.getCode()), e.getCode());
            for (int i = 0; i < 5; i++) f.send(f.alice, "msg " + i);
            ChatException r = expect(ChatException.class, () -> f.send(f.alice, "one too many"));
            check("RATE_LIMITED".equals(r.getCode()), r.getCode());
        });

        // ------------------------------------------------------- U4 / U11
        System.out.println("U4 / U11 Chat-side enforcement");
        test("approve delivers, second decision is refused", () -> {
            Fixture f = new Fixture();
            f.stub.next = EvaluationStatus.REVIEW;
            String r = f.send(f.alice, "borderline");
            String reviewId = Json.str(Json.parseObject(r), "reviewId");
            f.module.sendMessages().resolveReview(reviewId, true, "mod_alex", "ok");
            check(f.module.records().require(f.id(r)).getState() == DeliveryState.DELIVERED, "delivered");
            check(f.guild.getChannel("ch-general").findMessage(f.id(r)) != null, "visible");
            ChatException e = expect(ChatException.class, () -> f.module.sendMessages().resolveReview(reviewId, false, "mod_sam", "no"));
            check(e.getHttpStatus() == 409, "already handled");
        });
        test("moderator-rejected reviews also appear in blocked listing", () -> {
            Fixture f = new Fixture();
            f.stub.next = EvaluationStatus.REVIEW;
            String sent = f.send(f.alice, "borderline");
            String reviewId = Json.str(Json.parseObject(sent), "reviewId");
            f.module.sendMessages().resolveReview(reviewId, false, "mod_alex", "Confirmed violation");
            List<MessageRecord> blocked = f.module.records().forState(DeliveryState.BLOCKED);
            check(blocked.size() == 1, "rejected review appears in blocked listing");
            check("mod_alex".equals(blocked.get(0).getLastDecisionBy()), "reviewer recorded");
            check(blocked.get(0).getModerationVerdict() != null, "original review evidence retained");
        });
        test("reject marks Blocked and notifies sender", () -> {
            Fixture f = new Fixture();
            f.stub.next = EvaluationStatus.REVIEW;
            String r = f.send(f.alice, "borderline");
            f.module.sendMessages().resolveReview(Json.str(Json.parseObject(r), "reviewId"), false, "mod_alex", "rude");
            check(f.module.records().require(f.id(r)).getState() == DeliveryState.BLOCKED, "blocked");
            check(f.module.notifications().unreadCount(f.alice.getId()) == 1, "notified");
        });
        test("remove and restore change visibility", () -> {
            Fixture f = new Fixture();
            String id = f.id(f.send(f.alice, "hello"));
            f.module.staffDecisions().remove(id, "mod_alex", "spam");
            check(f.guild.getChannel("ch-general").findMessage(id) == null, "removed");
            f.module.staffDecisions().reinstate(id, "mod_sam", "fine");
            check(f.guild.getChannel("ch-general").findMessage(id) != null, "restored");
            expect(ChatException.class, () -> f.module.staffDecisions().reinstate(id, "mod_sam", "again"));
        });
        test("escalated case needs an Admin to finalise", () -> {
            Fixture f = new Fixture();
            String id = f.id(f.send(f.alice, "hello"));
            String caseId = f.module.reports().report(id, f.bob.getId(), "bob", "spam").reportCase.getId();
            expect(ChatException.class, () -> f.module.reports().decide(caseId, ReportService.Action.ESCALATE, "mod_alex", false, ""));
            f.module.reports().decide(caseId, ReportService.Action.ESCALATE, "mod_alex", false, "unsure");
            expect(ChatException.class, () -> f.module.reports().decide(caseId, ReportService.Action.REMOVE, "mod_sam", false, "x"));
            f.module.reports().decide(caseId, ReportService.Action.REMOVE, "admin", true, "confirmed");
            check(f.module.records().require(id).getState() == DeliveryState.REMOVED, "removed by admin");
        });

        // ------------------------------------------------------------- U5
        System.out.println("U5 View Message Status / Report");
        test("status list and filter", () -> {
            Fixture f = new Fixture();
            f.send(f.alice, "one");
            f.stub.next = EvaluationStatus.REJECT;
            f.send(f.alice, "two");
            check(f.module.records().forAuthor(f.alice.getId(), null).size() == 2, "all");
            check(f.module.records().forAuthor(f.alice.getId(), DeliveryState.BLOCKED).size() == 1, "blocked filter");
            check(f.module.records().forAuthor(f.bob.getId(), null).isEmpty(), "empty for bob");
        });
        test("report rules: not own, once per user, joins case, stays visible", () -> {
            Fixture f = new Fixture();
            String id = f.id(f.send(f.alice, "hello"));
            expect(ChatException.class, () -> f.module.reports().report(id, f.alice.getId(), "alice", "mine"));
            ReportService.Outcome o1 = f.module.reports().report(id, f.bob.getId(), "bob", "spam");
            expect(ChatException.class, () -> f.module.reports().report(id, f.bob.getId(), "bob", "again"));
            ReportService.Outcome o2 = f.module.reports().report(id, f.mod.getId(), "mod_alex", "agree");
            check(!o1.joinedExistingCase && o2.joinedExistingCase, "duplicates share a case");
            check(o1.reportCase.getId().equals(o2.reportCase.getId()), "same case");
            check(f.guild.getChannel("ch-general").findMessage(id) != null, "not hidden automatically");
        });

        // ------------------------------------------------------------- U6
        System.out.println("U6 Submit Appeal");
        test("appeal once, with reason, only for Blocked/Removed", () -> {
            Fixture f = new Fixture();
            String delivered = f.id(f.send(f.alice, "hello"));
            expect(ChatException.class, () -> f.module.appeals().submit(f.alice.getId(), "alice", Appeal.TargetType.MESSAGE, delivered, "please reconsider"));
            f.stub.next = EvaluationStatus.REJECT;
            String blocked = f.id(f.send(f.alice, "bad"));
            expect(ChatException.class, () -> f.module.appeals().submit(f.alice.getId(), "alice", Appeal.TargetType.MESSAGE, blocked, ""));
            expect(ChatException.class, () -> f.module.appeals().submit(f.bob.getId(), "bob", Appeal.TargetType.MESSAGE, blocked, "not mine at all"));
            Appeal a = f.module.appeals().submit(f.alice.getId(), "alice", Appeal.TargetType.MESSAGE, blocked, "It was a quote from a film.");
            check(a.getState() == Appeal.State.SUBMITTED, "submitted");
            expect(ChatException.class, () -> f.module.appeals().submit(f.alice.getId(), "alice", Appeal.TargetType.MESSAGE, blocked, "second time please"));
        });
        test("overturned appeal delivers the blocked message", () -> {
            Fixture f = new Fixture();
            f.stub.next = EvaluationStatus.REJECT;
            String blocked = f.id(f.send(f.alice, "bad"));
            Appeal a = f.module.appeals().submit(f.alice.getId(), "alice", Appeal.TargetType.MESSAGE, blocked, "It was a quote from a film.");
            f.module.appeals().decide(a.getId(), AppealService.Action.START_REVIEW, "mod_alex", null);
            f.module.appeals().decide(a.getId(), AppealService.Action.OVERTURN, "mod_alex", "context ok");
            check(a.getState() == Appeal.State.OVERTURNED, "overturned");
            check(f.guild.getChannel("ch-general").findMessage(blocked) != null, "now visible");
        });
        test("original decision maker cannot resolve the appeal; penalty appeal lifts mute", () -> {
            Fixture f = new Fixture();
            String pen = f.module.restrictions().mute(f.bob.getId(), 15, "mod_alex", "spam");
            Appeal a = f.module.appeals().submit(f.bob.getId(), "bob", Appeal.TargetType.PENALTY, pen, "I was not spamming at all.");
            expect(ChatException.class, () -> f.module.appeals().decide(a.getId(), AppealService.Action.OVERTURN, "mod_alex", "ok"));
            f.module.appeals().decide(a.getId(), AppealService.Action.OVERTURN, "mod_sam", "pardon");
            check(f.send(f.bob, "back again").contains("DELIVERED"), "can send after pardon");
        });

        // ----------------------------------------------------------- misc
        System.out.println("Utilities");
        test("JSON parser handles escapes and nested objects", () -> {
            Map<String, Object> m = Json.parseObject("{\"a\":\"x\\\"y\\n\",\"n\":3,\"b\":true,\"o\":{\"id\":\"att-1\"},\"arr\":[1,2]}");
            check("x\"y\n".equals(m.get("a")), "escape");
            check(Long.valueOf(3).equals(m.get("n")), "number");
            check("att-1".equals(Json.str(Json.child(m, "o"), "id")), "nested");
            expect(IllegalArgumentException.class, () -> Json.parseObject("{\"a\":"));
        });
        test("delivery state machine refuses illegal moves", () -> {
            check(DeliveryState.PENDING_REVIEW.canMoveTo(DeliveryState.DELIVERED), "pending->delivered");
            check(!DeliveryState.BLOCKED.canMoveTo(DeliveryState.REMOVED), "blocked->removed not allowed");
            check(!DeliveryState.DELIVERED.canMoveTo(DeliveryState.PENDING_REVIEW), "no going back to pending");
        });

        System.out.println();
        System.out.println("Result: " + passed + " passed, " + failures.size() + " failed");
        if (!failures.isEmpty()) System.exit(1);
    }
}
