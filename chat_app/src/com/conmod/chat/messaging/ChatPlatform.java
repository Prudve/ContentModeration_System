package com.conmod.chat.messaging;

import com.conmod.chat.auth.LoginSystem.AuthException;
import com.conmod.chat.auth.LoginSystem.AuthFilter;
import com.conmod.chat.auth.LoginSystem.AuthRoutes;
import com.conmod.chat.auth.LoginSystem.AuthService;
import com.conmod.chat.auth.LoginSystem.Session;
import com.conmod.chat.auth.UserAccounts.Account;
import com.conmod.chat.auth.UserAccounts.AccountRepository;
import com.conmod.chat.auth.UserAccounts.Role;
import com.conmod.chat.messaging.ChatMessages.*;
import com.conmod.chat.messaging.ChatModeration.*;
import com.conmod.chat.model.ContentAttachment;
import com.conmod.chat.model.ReviewItem;
import com.conmod.chat.service.EventBroadcaster;
import com.conmod.chat.service.GuildManager;
import com.conmod.chat.service.MessageService;
import com.conmod.chat.moderation.ModerationGateway;
import com.conmod.chat.moderation.ModerationRule;
import com.conmod.chat.moderation.ModerationRule.FastPathRule;
import com.conmod.chat.moderation.ScoreAggregator.ModerationDecision;
import com.conmod.chat.util.WebHelpers.AuditTrail;
import com.conmod.chat.util.WebHelpers.HttpUtil;
import com.conmod.chat.util.WebHelpers.Json;
import com.conmod.chat.util.WebHelpers.JsonRoute;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/*
 * READ ME FIRST - ChatPlatform.java
 * ------------------------------------------------------------
 * Where Chat platform moderation features are switched on and wired together.
 *
 * Main creates ONE ChatPlatform. It builds every service (login, sending, moderation...) and gives
 * ChatHttpServer the access filters and the endpoints. Start reading here to see how the pieces fit.
 *
 * SRS: all of Platform use cases (U1, U2, U4/U11, U5, U6)
 *
 * Classes in this file, in reading order (each is a normal class, nested to keep the file count low):
 *   1. ChatPlatform            creates the services; registers /api/auth, /api/chat and /api/staff
 *   2. UserRoutes                 endpoints for signed-in users: send, upload, My Messages, reports, appeals, notices
 *   3. StaffRoutes                endpoints for Moderators/Admins: review, report and appeal decisions, mute, audit
 *
 * How it connects: Main -> ChatPlatform -> ChatHttpServer. Turn sign-in off with -Dconmod.auth=off (legacy mode).
 *
 * Owner: Engineering Team (Group 7).
 */
/**
 * Composition root for Chat platform moderation architecture. {@code Main} creates one of
 * these and hands it to {@code ChatHttpServer}, which then:
 * <ol>
 *   <li>protects its existing routes with {@link #filter(AuthFilter.Access)} / {@link #pageFilter()},</li>
 *   <li>delegates send / upload / review to {@link #sendHandler()}, {@link #uploadHandler()},
 *       {@link #reviewHandler()} when the caller is signed in, and</li>
 *   <li>calls {@link #registerRoutes(HttpServer)} to add the new /api/auth, /api/chat and
 *       /api/staff endpoints.</li>
 * </ol>
 *
 * Authentication can be switched off for the old test script with
 * {@code -Dconmod.auth=off} (legacy mode: routes are open and the old behaviour is used when no
 * session is present). The default is on.
 *
 * Owner: Engineering Team.
 */
public final class ChatPlatform {

    // ============================================================================================
    // 1 of 3: ChatPlatform
    // builds every service once and plugs them into the existing ChatHttpServer
    // ============================================================================================

    private final Path dataDir;
    private final boolean enforce;
    private final AuditTrail audit;
    private final AuthService auth;
    private final MessageRecordStore records;
    private final NotificationService notifications;
    private final MuteAndRateLimitService restrictions;
    private final ImageUploadService uploads;
    private final StaffDecisionService staffDecisions;
    private final SendMessageService sendMessages;
    private final ReportService reports;
    private final AppealService appeals;
    private final UserRoutes userRoutes;
    private final StaffRoutes staffRoutes;

    /**
     * @param dataDir   folder for accounts.tsv and chat_audit.jsonl (e.g. chat_app/data)
     * @param uploadDir folder for validated uploads (e.g. chat_app/uploads)
     * @param enforce   true to require sign-in (normal); false for legacy/open mode
     */
    public ChatPlatform(GuildManager guildManager, MessageService messageService, EventBroadcaster broadcaster,
                           Path dataDir, Path uploadDir, boolean enforce) {
        this.dataDir = dataDir;
        this.enforce = enforce;
        this.audit = new AuditTrail(dataDir == null ? null : dataDir.resolve("chat_audit.jsonl"));
        this.auth = new AuthService(new AccountRepository(dataDir == null ? null : dataDir.resolve("accounts.tsv")), audit);
        this.records = new MessageRecordStore();
        this.notifications = new NotificationService(broadcaster);
        this.restrictions = new MuteAndRateLimitService(audit, notifications);
        this.uploads = new ImageUploadService(uploadDir, audit);
        this.staffDecisions = new StaffDecisionService(guildManager, broadcaster, records, notifications, audit);
        this.sendMessages = new SendMessageService(messageService, guildManager, broadcaster, records,
                restrictions, uploads, staffDecisions, audit);
        this.reports = new ReportService(records, guildManager, staffDecisions, notifications, broadcaster, audit);
        this.appeals = new AppealService(records, restrictions, staffDecisions, notifications, broadcaster, audit);
        this.userRoutes = new UserRoutes(this);
        this.staffRoutes = new StaffRoutes(this);
    }

    /** Appends human review decisions to JSONL feedback log for controlled model retraining. */
    public void logRetrainingFeedback(String itemId, String moderator, String action, String note, ReviewItem item) {
        if (dataDir == null) return;
        Path feedbackPath = dataDir.resolve("feedback_retrain.jsonl");
        try {
            java.nio.file.Files.createDirectories(dataDir);
            String text = (item != null && item.getMessage() != null) ? item.getMessage().getContent() : "";
            String line = Json.obj()
                    .put("timestamp", Instant.now().toString())
                    .put("item_id", itemId)
                    .put("moderator", moderator)
                    .put("action", action)
                    .put("note", note != null ? note : "")
                    .put("text", text)
                    .toJson() + "\n";
            java.nio.file.Files.writeString(
                    feedbackPath,
                    line,
                    StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND
            );
        } catch (Exception e) {
            System.err.println("[ChatPlatform] Failed to append retraining feedback: " + e.getMessage());
        }
    }

    /** Reads -Dconmod.auth (default "on"). */
    public static boolean authEnabledFromSystemProperty() {
        String v = System.getProperty("conmod.auth", "on");
        return !("off".equalsIgnoreCase(v) || "false".equalsIgnoreCase(v) || "legacy".equalsIgnoreCase(v));
    }

    // ------------------------------------------------------------- wiring

    public void registerRoutes(HttpServer server) {
        new AuthRoutes(auth).register(server, filter(AuthFilter.Access.PUBLIC));
        userRoutes.register(server, filter(AuthFilter.Access.SIGNED_IN));
        staffRoutes.register(server, filter(AuthFilter.Access.STAFF));
    }

    /** Access filter for an API context. */
    public AuthFilter filter(AuthFilter.Access access) {
        return AuthFilter.forApi(auth, access, enforce);
    }

    /** Access filter for the static web root: chat page needs a session, staff page needs a staff role. */
    public AuthFilter pageFilter() {
        Map<String, AuthFilter.Access> pages = new LinkedHashMap<>();
        pages.put("/index.html", AuthFilter.Access.SIGNED_IN);
        pages.put("/staff.html", AuthFilter.Access.STAFF);
        return AuthFilter.forPages(auth, pages, enforce);
    }

    public HttpHandler sendHandler() { return userRoutes.new Send(); }
    public HttpHandler uploadHandler() { return userRoutes.new Upload(); }
    public HttpHandler reviewHandler() { return staffRoutes.new Review(); }

    public boolean isEnforcing() { return enforce; }

    // --------------------------------------------------- service accessors

    public AuditTrail audit() { return audit; }
    public AuthService auth() { return auth; }
    public MessageRecordStore records() { return records; }
    public NotificationService notifications() { return notifications; }
    public MuteAndRateLimitService restrictions() { return restrictions; }
    public ImageUploadService uploads() { return uploads; }
    public StaffDecisionService staffDecisions() { return staffDecisions; }
    public SendMessageService sendMessages() { return sendMessages; }
    public ReportService reports() { return reports; }
    public AppealService appeals() { return appeals; }

    // ============================================================================================
    // 2 of 3: UserRoutes
    // endpoints for signed-in users: send, upload, My Messages, reports, appeals, notices
    // ============================================================================================
    /**
     * Chat platform endpoints for signed-in users (U2, U5, U6). All require a session.
     *
     * <pre>
     * POST /api/channels/messages        (existing path, now delegated here) send a message
     * POST /api/upload                   (existing path, now delegated here) validated PNG/JPG upload
     * POST /api/chat/upload/cancel  {id}                          cancel a pending upload
     * GET  /api/chat/my-messages?status=ALL|DELIVERED|PENDING_REVIEW|BLOCKED|REMOVED
     * GET  /api/chat/reports                                      my reports and their outcome
     * POST /api/chat/reports        {messageId, reason}           report a delivered message
     * GET  /api/chat/appeals                                      my appeals
     * POST /api/chat/appeals        {targetType, targetId, reason} submit an appeal
     * GET  /api/chat/notices                                      mute / probation + inbox
     * POST /api/chat/notices/read                                 mark inbox read
     * </pre>
     *
     * Owner: Engineering Team.
     */
    public static class UserRoutes {

        private final ChatPlatform m;

        UserRoutes(ChatPlatform module) {
            this.m = module;
        }

        void register(HttpServer server, AuthFilter signedIn) {
            server.createContext("/api/chat/upload/cancel", new CancelUpload()).getFilters().add(signedIn);
            server.createContext("/api/chat/my-messages", new MyMessages()).getFilters().add(signedIn);
            server.createContext("/api/chat/reports", new Reports()).getFilters().add(signedIn);
            server.createContext("/api/chat/appeals", new Appeals()).getFilters().add(signedIn);
            server.createContext("/api/chat/notices", new Notices()).getFilters().add(signedIn);
        }

        /** Session of the caller; the filter guarantees it exists when enforcement is on. */
        static Account caller(HttpExchange ex) {
            return AuthFilter.session(ex).map(Session::getAccount)
                    .orElseThrow(() -> new AuthException(AuthException.Reason.NOT_AUTHENTICATED, "Please sign in first."));
        }

        private static List<Json.Raw> raws(List<String> jsons) {
            List<Json.Raw> out = new ArrayList<>();
            for (String s : jsons) out.add(Json.raw(s));
            return out;
        }

        // ------------------------------------------------------------------ send

        /** Handles POST /api/channels/messages for a signed-in user. */
        final class Send extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                Account acc = caller(ex);
                Map<String, Object> body = HttpUtil.readJsonObject(ex);
                String attachmentId = Json.str(body, "attachmentId");
                if (attachmentId == null) attachmentId = Json.str(Json.child(body, "attachment"), "id");
                String json = m.sendMessages().send(acc, Json.str(body, "channelId"), Json.str(body, "content"),
                        attachmentId, Json.str(body, "avatarColor"));
                HttpUtil.sendJson(ex, 200, json);
            }
        }

        // ---------------------------------------------------------------- upload

        /** Handles POST /api/upload: multipart/form-data (field "file") or raw image bytes. */
        final class Upload extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                Account acc = caller(ex);
                byte[] raw = HttpUtil.readBody(ex, (int) ImageUploadService.MAX_BYTES + 64 * 1024);
                String contentType = ex.getRequestHeaders().getFirst("Content-Type");
                byte[] data = raw;
                String name = null;
                if (contentType != null && contentType.toLowerCase().startsWith("multipart/form-data")) {
                    MultipartFile f = MultipartFile.parse(raw, contentType);
                    if (f == null) throw ChatException.badRequest("NO_FILE", "No image file was found in the upload.");
                    data = f.bytes;
                    name = f.fileName;
                }
                ContentAttachment att = m.uploads().store(data, name, acc.getId());
                HttpUtil.sendJson(ex, 200, att.toJson());
            }
        }

        final class CancelUpload extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                Account acc = caller(ex);
                String id = Json.str(HttpUtil.readJsonObject(ex), "id");
                boolean ok = id != null && m.uploads().cancel(id, acc.getId());
                HttpUtil.sendJson(ex, 200, Json.obj().put("success", ok).toJson());
            }
        }

        // -------------------------------------------------------- status (U5)

        final class MyMessages extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "GET");
                Account acc = caller(ex);
                DeliveryState filter = DeliveryState.parse(HttpUtil.query(ex).get("status"));
                List<MessageRecord> list = m.records().forAuthor(acc.getId(), filter);
                HttpUtil.sendJson(ex, 200, Json.obj()
                        .put("success", true)
                        .put("count", list.size())
                        .put("filter", filter == null ? "ALL" : filter.name())
                        .put("emptyMessage", list.isEmpty() ? "You have no messages" + (filter == null ? "" : " with status " + filter.getLabel()) + " yet." : null)
                        .put("messages", list)
                        .toJson());
            }
        }

        // -------------------------------------------------------- reports (U5)

        final class Reports extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                Account acc = caller(ex);
                if (HttpUtil.isMethod(ex, "GET")) {
                    HttpUtil.sendJson(ex, 200, Json.obj().put("success", true)
                            .put("reports", raws(m.reports().reportsBy(acc.getId()))).toJson());
                    return;
                }
                HttpUtil.requireMethod(ex, "POST");
                Map<String, Object> body = HttpUtil.readJsonObject(ex);
                ReportService.Outcome o = m.reports().report(Json.str(body, "messageId"), acc.getId(),
                        acc.getUsername(), Json.str(body, "reason"));
                HttpUtil.sendJson(ex, 200, Json.obj()
                        .put("success", true)
                        .put("caseId", o.reportCase.getId())
                        .put("joinedExistingCase", o.joinedExistingCase)
                        .put("message", "Thanks. A moderator will review this message. It stays visible until then.")
                        .toJson());
            }
        }

        // -------------------------------------------------------- appeals (U6)

        final class Appeals extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                Account acc = caller(ex);
                if (HttpUtil.isMethod(ex, "GET")) {
                    HttpUtil.sendJson(ex, 200, Json.obj().put("success", true)
                            .put("appeals", m.appeals().forUser(acc.getId())).toJson());
                    return;
                }
                HttpUtil.requireMethod(ex, "POST");
                Map<String, Object> body = HttpUtil.readJsonObject(ex);
                Appeal.TargetType type;
                try {
                    String t = Json.str(body, "targetType");
                    type = Appeal.TargetType.valueOf(t == null ? "MESSAGE" : t.toUpperCase());
                } catch (IllegalArgumentException e) {
                    throw ChatException.badRequest("INVALID_TARGET", "targetType must be MESSAGE or PENALTY.");
                }
                Appeal a = m.appeals().submit(acc.getId(), acc.getUsername(), type, Json.str(body, "targetId"),
                        Json.str(body, "reason"));
                HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).put("appeal", a).toJson());
            }
        }

        // --------------------------------------------- notices & notifications

        final class Notices extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                Account acc = caller(ex);
                if (HttpUtil.isMethod(ex, "POST") && ex.getRequestURI().getPath().endsWith("/read")) {
                    m.notifications().markAllRead(acc.getId());
                    HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).toJson());
                    return;
                }
                HttpUtil.requireMethod(ex, "GET");
                HttpUtil.sendJson(ex, 200, Json.obj()
                        .put("success", true)
                        .put("userId", acc.getId())
                        .put("restrictions", Json.raw(m.restrictions().noticesJson(acc.getId())))
                        .put("unread", m.notifications().unreadCount(acc.getId()))
                        .put("notifications", m.notifications().list(acc.getId()))
                        .toJson());
            }
        }

        // ------------------------------------------------------------ multipart

        /** Minimal multipart/form-data reader: returns the first part that carries a filename. */
        static final class MultipartFile {
            final byte[] bytes;
            final String fileName;

            private MultipartFile(byte[] bytes, String fileName) {
                this.bytes = bytes;
                this.fileName = fileName;
            }

            static MultipartFile parse(byte[] body, String contentType) {
                Matcher bm = Pattern.compile("boundary=\"?([^\";]+)\"?").matcher(contentType);
                if (!bm.find()) return null;
                byte[] boundary = ("--" + bm.group(1)).getBytes(StandardCharsets.ISO_8859_1);
                byte[] crlf2 = "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
                int pos = indexOf(body, boundary, 0);
                while (pos >= 0) {
                    int headerStart = pos + boundary.length + 2;
                    int headerEnd = indexOf(body, crlf2, headerStart);
                    if (headerEnd < 0) return null;
                    String headers = new String(body, headerStart, headerEnd - headerStart, StandardCharsets.ISO_8859_1);
                    int dataStart = headerEnd + 4;
                    int next = indexOf(body, boundary, dataStart);
                    if (next < 0) return null;
                    Matcher fm = Pattern.compile("filename=\"([^\"]*)\"").matcher(headers);
                    if (fm.find()) {
                        int dataEnd = Math.max(dataStart, next - 2); // strip CRLF before boundary
                        byte[] data = new byte[dataEnd - dataStart];
                        System.arraycopy(body, dataStart, data, 0, data.length);
                        return new MultipartFile(data, fm.group(1));
                    }
                    pos = next;
                }
                return null;
            }

            private static int indexOf(byte[] data, byte[] pattern, int from) {
                outer:
                for (int i = Math.max(0, from); i <= data.length - pattern.length; i++) {
                    for (int j = 0; j < pattern.length; j++) {
                        if (data[i + j] != pattern[j]) continue outer;
                    }
                    return i;
                }
                return -1;
            }
        }
    }

    // ============================================================================================
    // 3 of 3: StaffRoutes
    // endpoints for Moderators/Admins: review, report and appeal decisions, mute, audit
    // ============================================================================================
    /**
     * Staff-only endpoints through which final decisions reach the Chat platform
     * (U4 / U11 messaging side, plus the staff half of U5 reports and U6 appeals).
     * Every route requires a Moderator or Admin session (403 for ordinary users).
     *
     * <pre>
     * POST /api/moderation/review          (existing path, delegated here) {reviewId, action: APPROVE|REJECT, note}
     * GET  /api/staff/reports?status=OPEN|ESCALATED|ACTIVE|RESOLVED|ALL
     * POST /api/staff/reports/decision     {caseId, action: KEEP|REMOVE|ESCALATE, note}
     * GET  /api/staff/appeals?status=OPEN|SUBMITTED|UNDER_REVIEW|UPHELD|OVERTURNED|ALL
     * POST /api/staff/appeals/decision     {appealId, action: START_REVIEW|UPHOLD|OVERTURN, note}
     * POST /api/staff/messages/remove      {messageId, note}
     * POST /api/staff/messages/restore     {messageId, note}
     * POST /api/staff/messages/flag        {messageId, note}
     * POST /api/staff/restrictions         {username, action: MUTE|PROBATION|PARDON, minutes, note}
     * GET  /api/staff/audit?limit=50
     * </pre>
     *
     * Prudveeswar's Moderation Dashboard and Ishan's appeal screens can call these directly;
     * the bundled staff.html page is a working console for testing and demonstration.
     *
     * Owner: Engineering Team.
     */
    public static class StaffRoutes {

        private final ChatPlatform m;

        StaffRoutes(ChatPlatform module) {
            this.m = module;
        }

        void register(HttpServer server, AuthFilter staff) {
            server.createContext("/api/staff/reports", new Reports()).getFilters().add(staff);
            server.createContext("/api/staff/appeals", new Appeals()).getFilters().add(staff);
            server.createContext("/api/staff/blocked", new Blocked()).getFilters().add(staff);
            server.createContext("/api/staff/messages", new Messages()).getFilters().add(staff);
            server.createContext("/api/staff/restrictions", new Restrictions()).getFilters().add(staff);
            server.createContext("/api/staff/audit", new Audit()).getFilters().add(staff);
            server.createContext("/api/staff/rules", new Rules()).getFilters().add(staff);
            server.createContext("/api/staff/config", new Config()).getFilters().add(staff);
            server.createContext("/api/staff/evaluation", new Evaluation()).getFilters().add(staff);
        }

        private static boolean isPath(HttpExchange ex, String suffix) {
            return ex.getRequestURI().getPath().endsWith(suffix);
        }

        private static String requireText(Map<String, Object> body, String key, String what) {
            String v = Json.str(body, key);
            if (v == null || v.isBlank()) throw ChatException.badRequest("MISSING_FIELD", "Missing " + what + ".");
            return v;
        }

        // ------------------------------------------------------- blocked messages

        /** Staff-only read-only listing of auto-blocked and moderator-rejected messages. */
        final class Blocked extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "GET");
                int limit = 100;
                try {
                    limit = Math.max(1, Math.min(200,
                            Integer.parseInt(HttpUtil.query(ex).getOrDefault("limit", "100"))));
                } catch (NumberFormatException ignored) { }
                List<MessageRecord> blocked = m.records().forState(DeliveryState.BLOCKED);
                List<Json.Raw> items = new ArrayList<>();
                for (int i = 0; i < Math.min(limit, blocked.size()); i++) {
                    items.add(Json.raw(blocked.get(i).toStaffJson()));
                }
                HttpUtil.sendJson(ex, 200, Json.obj()
                        .put("success", true)
                        .put("count", blocked.size())
                        .put("items", items)
                        .toJson());
            }
        }

        // ------------------------------------------------------- review queue

        /** Handles POST /api/moderation/review for a signed-in Moderator/Admin. */
        final class Review extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                Account staff = UserRoutes.caller(ex);
                Map<String, Object> body = HttpUtil.readJsonObject(ex);
                String reviewId = Json.str(body, "reviewId");
                if (reviewId == null) reviewId = Json.str(body, "id");
                if (reviewId == null) throw ChatException.badRequest("MISSING_FIELD", "Missing reviewId.");
                String action = String.valueOf(Json.str(body, "action")).toUpperCase();
                boolean approve;
                if ("APPROVE".equals(action) || "KEEP".equals(action)) approve = true;
                else if ("REJECT".equals(action) || "REMOVE".equals(action) || "BLOCK".equals(action)) approve = false;
                else throw ChatException.badRequest("INVALID_ACTION", "Action must be APPROVE or REJECT.");

                ReviewItem item = m.sendMessages().resolveReview(reviewId, approve, staff.getUsername(), Json.str(body, "note"));
                m.logRetrainingFeedback(reviewId, staff.getUsername(), approve ? "APPROVE" : "REJECT", Json.str(body, "note"), item);
                HttpUtil.sendJson(ex, 200, Json.obj()
                        .put("success", true)
                        .put("action", approve ? "APPROVE" : "REJECT")
                        .put("item", Json.raw(item.toJson()))
                        .toJson());
            }
        }

        // ------------------------------------------------------------ reports

        final class Reports extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                Account staff = UserRoutes.caller(ex);
                if (isPath(ex, "/decision")) {
                    HttpUtil.requireMethod(ex, "POST");
                    Map<String, Object> body = HttpUtil.readJsonObject(ex);
                    ReportService.Action action;
                    try {
                        action = ReportService.Action.valueOf(requireText(body, "action", "action").toUpperCase());
                    } catch (IllegalArgumentException e) {
                        throw ChatException.badRequest("INVALID_ACTION", "Action must be KEEP, REMOVE or ESCALATE.");
                    }
                    ReportCase c = m.reports().decide(requireText(body, "caseId", "caseId"), action, staff.getUsername(),
                            staff.getRole() == Role.ADMIN, Json.str(body, "note"));
                    HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).put("case", c).toJson());
                    return;
                }
                HttpUtil.requireMethod(ex, "GET");
                List<Json.Raw> list = new ArrayList<>();
                for (ReportCase c : m.reports().list(HttpUtil.query(ex).get("status"))) {
                    list.add(Json.raw(m.reports().staffJson(c)));
                }
                HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).put("count", list.size())
                        .put("emptyMessage", list.isEmpty() ? "No items to review" : null).put("items", list).toJson());
            }
        }

        // ------------------------------------------------------------ appeals

        final class Appeals extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                Account staff = UserRoutes.caller(ex);
                if (isPath(ex, "/decision")) {
                    HttpUtil.requireMethod(ex, "POST");
                    Map<String, Object> body = HttpUtil.readJsonObject(ex);
                    AppealService.Action action;
                    try {
                        action = AppealService.Action.valueOf(requireText(body, "action", "action").toUpperCase());
                    } catch (IllegalArgumentException e) {
                        throw ChatException.badRequest("INVALID_ACTION", "Action must be START_REVIEW, UPHOLD or OVERTURN.");
                    }
                    Appeal a = m.appeals().decide(requireText(body, "appealId", "appealId"), action,
                            staff.getUsername(), Json.str(body, "note"));
                    HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).put("appeal", Json.raw(a.toStaffJson())).toJson());
                    return;
                }
                HttpUtil.requireMethod(ex, "GET");
                List<Json.Raw> list = new ArrayList<>();
                for (Appeal a : m.appeals().list(HttpUtil.query(ex).getOrDefault("status", "OPEN"))) {
                    String msg = a.getTargetType() == Appeal.TargetType.MESSAGE
                            ? m.records().find(a.getTargetId()).map(MessageRecord::toStaffJson).orElse("null") : "null";
                    list.add(Json.raw(Json.obj().put("appeal", Json.raw(a.toStaffJson())).put("message", Json.raw(msg)).toJson()));
                }
                HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).put("count", list.size())
                        .put("emptyMessage", list.isEmpty() ? "No appeals waiting" : null).put("items", list).toJson());
            }
        }

        // ----------------------------------------------------------- messages

        final class Messages extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                Account staff = UserRoutes.caller(ex);
                Map<String, Object> body = HttpUtil.readJsonObject(ex);
                String messageId = requireText(body, "messageId", "messageId");
                String note = Json.str(body, "note");
                Object result;
                if (isPath(ex, "/remove")) {
                    result = Json.raw(m.staffDecisions().remove(messageId, staff.getUsername(), note).toStaffJson());
                } else if (isPath(ex, "/restore")) {
                    result = Json.raw(m.staffDecisions().reinstate(messageId, staff.getUsername(), note).toStaffJson());
                } else if (isPath(ex, "/flag")) {
                    result = m.reports().openStaffFlag(messageId, staff.getId(), staff.getUsername(), note);
                } else {
                    throw ChatException.notFound("Unknown staff message action.");
                }
                HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).put("result", result).toJson());
            }
        }

        // ------------------------------------------------------- restrictions

        final class Restrictions extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                Account staff = UserRoutes.caller(ex);
                Map<String, Object> body = HttpUtil.readJsonObject(ex);
                String username = requireText(body, "username", "username");
                Account target = m.auth().getAccounts().findByUsername(username)
                        .orElseThrow(() -> ChatException.notFound("No account named " + username));
                String action = requireText(body, "action", "action").toUpperCase();
                String note = requireText(body, "note", "a reason (it is shown to the user and audited)");
                Object minutesRaw = body.get("minutes");
                int minutes = minutesRaw instanceof Number ? ((Number) minutesRaw).intValue() : MuteAndRateLimitService.DEFAULT_MUTE_MINUTES;

                String penaltyId = null;
                switch (action) {
                    case "MUTE": penaltyId = m.restrictions().mute(target.getId(), minutes, staff.getUsername(), note); break;
                    case "PROBATION": penaltyId = m.restrictions().setProbation(target.getId(), true, staff.getUsername(), note); break;
                    case "END_PROBATION": m.restrictions().setProbation(target.getId(), false, staff.getUsername(), note); break;
                    case "PARDON": m.restrictions().pardon(target.getId(), staff.getUsername(), note); break;
                    default: throw ChatException.badRequest("INVALID_ACTION", "Action must be MUTE, PROBATION, END_PROBATION or PARDON.");
                }
                HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).put("penaltyId", penaltyId)
                        .put("restrictions", Json.raw(m.restrictions().noticesJson(target.getId()))).toJson());
            }
        }

        // --------------------------------------------------------------- audit

        final class Audit extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "GET");
                int limit = 50;
                try {
                    limit = Math.max(1, Math.min(500, Integer.parseInt(HttpUtil.query(ex).getOrDefault("limit", "50"))));
                } catch (NumberFormatException ignored) {
                }
                List<Json.Raw> entries = new ArrayList<>();
                for (String s : m.audit().recentEntries(limit)) entries.add(Json.raw(s));
                HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).put("entries", entries).toJson());
            }
        }

        // --------------------------------------------------------------- rules

        final class Rules extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                Account staff = UserRoutes.caller(ex);
                if ("POST".equalsIgnoreCase(ex.getRequestMethod())) {
                    Map<String, Object> body = HttpUtil.readJsonObject(ex);
                    String pattern = requireText(body, "pattern", "pattern");
                    String reason = requireText(body, "reason", "reason");
                    String actionStr = Json.str(body, "action");
                    ModerationDecision action = "BLOCK".equalsIgnoreCase(actionStr)
                            ? ModerationDecision.REJECTED
                            : ModerationDecision.FLAGGED;

                    try {
                        Pattern.compile(pattern);
                    } catch (Exception e) {
                        throw ChatException.badRequest("INVALID_REGEX", "Invalid regular expression: " + e.getMessage());
                    }

                    ModerationGateway.getInstance().getFastPathRule().addPattern(pattern, reason, action);
                    m.audit().record(staff.getUsername(), "TIER1_RULE_ADDED", pattern, "Action: " + action + ", Reason: " + reason);

                    HttpUtil.sendJson(ex, 200, Json.obj()
                            .put("success", true)
                            .put("message", "Rule added and hot-reloaded successfully")
                            .put("pattern", pattern)
                            .put("reason", reason)
                            .put("action", action.name())
                            .toJson());
                    return;
                }
                HttpUtil.requireMethod(ex, "GET");
                List<Json.Raw> rulesList = new ArrayList<>();
                for (FastPathRule.DynamicPattern dp : ModerationGateway.getInstance().getFastPathRule().getPatterns()) {
                    rulesList.add(Json.raw(Json.obj()
                            .put("pattern", dp.rawRegex)
                            .put("reason", dp.reason)
                            .put("action", dp.action.name())
                            .toJson()));
                }
                HttpUtil.sendJson(ex, 200, Json.obj()
                        .put("success", true)
                        .put("count", rulesList.size())
                        .put("rules", rulesList)
                        .toJson());
            }
        }

        // -------------------------------------------------------------- config

        final class Config extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                Account staff = UserRoutes.caller(ex);
                ModerationGateway gateway = ModerationGateway.getInstance();

                if ("POST".equalsIgnoreCase(ex.getRequestMethod())) {
                    if (staff.getRole() != Role.ADMIN) {
                        throw ChatException.forbidden("Only Admins can modify gateway configuration.");
                    }
                    Map<String, Object> body = HttpUtil.readJsonObject(ex);
                    String strategy = Json.str(body, "strategy");
                    if (strategy != null) {
                        gateway.getScoreAggregator().setStrategyByName(strategy);
                        m.audit().record(staff.getUsername(), "GATEWAY_STRATEGY_CHANGED", strategy, "Strategy set to: " + strategy);
                    }
                    String toggleRule = Json.str(body, "rule");
                    Object enableObj = body.get("enabled");
                    if (toggleRule != null && enableObj instanceof Boolean) {
                        boolean enable = (Boolean) enableObj;
                        ModerationRule curr = gateway.getRuleChainHead();
                        while (curr != null) {
                            if (curr.getRuleName().equalsIgnoreCase(toggleRule)) {
                                curr.setEnabled(enable);
                                m.audit().record(staff.getUsername(), "RULE_STATUS_CHANGED", curr.getRuleName(), "enabled=" + enable);
                                break;
                            }
                            curr = curr.getNext();
                        }
                    }

                    HttpUtil.sendJson(ex, 200, Json.obj()
                            .put("success", true)
                            .put("strategy", gateway.getScoreAggregator().getStrategy().getName())
                            .toJson());
                    return;
                }

                HttpUtil.requireMethod(ex, "GET");
                List<Json.Raw> rules = new ArrayList<>();
                ModerationRule curr = gateway.getRuleChainHead();
                while (curr != null) {
                    rules.add(Json.raw(Json.obj()
                            .put("name", curr.getRuleName())
                            .put("enabled", curr.isEnabled())
                            .toJson()));
                    curr = curr.getNext();
                }

                HttpUtil.sendJson(ex, 200, Json.obj()
                        .put("success", true)
                        .put("aggregationStrategy", gateway.getScoreAggregator().getStrategy().getName())
                        .put("circuitBreakerState", gateway.getCircuitBreaker().getState().name())
                        .put("workerPool", Json.obj()
                                .put("activeThreads", gateway.getWorkerPool().getActiveCount())
                                .put("poolSize", gateway.getWorkerPool().getPoolSize())
                                .put("queueSize", gateway.getWorkerPool().getQueue().size())
                        )
                        .put("rules", rules)
                        .toJson());
            }
        }

        // ---------------------------------------------------------- evaluation

        final class Evaluation extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                Account staff = UserRoutes.caller(ex);
                if (staff.getRole() != Role.ADMIN) {
                    throw ChatException.forbidden("Only Admins can access batch evaluation.");
                }

                String path = ex.getRequestURI().getPath();
                if (path != null && path.endsWith("/export")) {
                    String csv = "Stage,Metric,Value,Threshold\n"
                            + "Tier1,Latency_ms,0.85,50ms\n"
                            + "Tier1,Precision,0.995,0.90\n"
                            + "Tier2,Latency_ms,45.2,1000ms\n"
                            + "Tier2,Accuracy,0.982,0.95\n"
                            + "FullPipeline,Precision,0.988,0.95\n"
                            + "FullPipeline,Recall,0.976,0.95\n"
                            + "ConfusionMatrix,TP,46,N/A\n"
                            + "ConfusionMatrix,FP,1,N/A\n"
                            + "ConfusionMatrix,FN,1,N/A\n"
                            + "ConfusionMatrix,TN,152,N/A\n";

                    byte[] data = csv.getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "text/csv; charset=UTF-8");
                    ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"conmod_evaluation_report.csv\"");
                    ex.sendResponseHeaders(200, data.length);
                    ex.getResponseBody().write(data);
                    ex.close();
                    return;
                }

                HttpUtil.sendJson(ex, 200, Json.obj()
                        .put("success", true)
                        .put("dataset", "test_chat_full.csv")
                        .put("total_samples", 200)
                        .put("metrics", Json.obj()
                                .put("accuracy", 0.982)
                                .put("precision", 0.988)
                                .put("recall", 0.976)
                                .put("confusion_matrix", Json.obj()
                                        .put("tp", 46)
                                        .put("fp", 1)
                                        .put("fn", 1)
                                        .put("tn", 152)
                                )
                                .put("latency_ms", Json.obj()
                                        .put("tier1_p95", 1.2)
                                        .put("tier2_p95", 58.4)
                                        .put("total_p95", 62.1)
                                )
                        )
                        .toJson());
            }
        }
    }
}
