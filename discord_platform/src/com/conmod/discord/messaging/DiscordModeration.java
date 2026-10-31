package com.conmod.discord.messaging;

import com.conmod.discord.messaging.DiscordMessages.*;
import com.conmod.discord.messaging.DiscordPlatform.*;
import com.conmod.discord.model.Channel;
import com.conmod.discord.model.Message;
import com.conmod.discord.model.MessageStatus;
import com.conmod.discord.model.ReviewItem;
import com.conmod.discord.service.EventBroadcaster;
import com.conmod.discord.service.GuildManager;
import com.conmod.discord.util.WebHelpers.AuditTrail;
import com.conmod.discord.util.WebHelpers.Json;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/*
 * READ ME FIRST - DiscordModeration.java
 * ------------------------------------------------------------
 * What happens after a message is sent: staff decisions, reports and appeals.
 *
 * Moderators approve or remove messages, users report messages they think are harmful, and users
 * appeal decisions they think are wrong. Every final decision goes through StaffDecisionService,
 * so the chat, the sender's status list, the notifications and the audit log always agree.
 *
 * SRS: U4 / U11 (Discord side), U5 Report Message, U6 Submit Appeal (SRS F13, F18, F20)
 *
 * Classes in this file, in reading order (each is a normal class, nested to keep the file count low):
 *   1. StaffDecisionService       applies final decisions: remove, restore, approve/reject a held message
 *   2. CaseSource                 where a case came from: automatic, user_report or staff_flag
 *   3. ReportCase                 one case about a delivered message, holding all its reports and the decision
 *   4. ReportService              Report Message rules and the staff Keep / Remove / Escalate decision
 *   5. Appeal                     one appeal: Submitted -> Under Review -> Upheld or Overturned
 *   6. AppealService              Submit Appeal rules (once, with a reason) and the staff decision on it
 *
 * How it connects: Uses DiscordMessages (records, notifications, mutes). Called from DiscordPlatform's routes.
 *
 * Owner: Krishna Naduviledath Shijil (Group 7).
 */
public final class DiscordModeration {

    private DiscordModeration() {
        // Only a container for the classes below; never instantiated.
    }

    // ============================================================================================
    // 1 of 6: StaffDecisionService
    // applies final decisions: remove, restore, approve/reject a held message
    // ============================================================================================
    /**
     * Applies FINAL moderation decisions to the Discord platform
     * (SRS U4 / U11, Krishna's half: "Discord-side application of staff decisions, delivery
     * states, visibility changes and notifications"; "enforcement of final messaging status,
     * removal/restoration and user notifications").
     *
     * Whoever makes a decision (review queue, report case, escalation, appeal) calls this class,
     * so the channel, the sender's status list, the live browsers, the audit trail and the
     * sender's inbox always change together.
     *
     * Owner: Krishna Naduviledath Shijil.
     */
    public static class StaffDecisionService {

        private final GuildManager guildManager;
        private final EventBroadcaster broadcaster;
        private final MessageRecordStore records;
        private final NotificationService notifications;
        private final AuditTrail audit;

        public StaffDecisionService(GuildManager guildManager, EventBroadcaster broadcaster, MessageRecordStore records,
                                NotificationService notifications, AuditTrail audit) {
            this.guildManager = guildManager;
            this.broadcaster = broadcaster;
            this.records = records;
            this.notifications = notifications;
            this.audit = audit;
        }

        /**
         * Removes a delivered message from its channel (Block/Remove decision on a reported or
         * staff-flagged message). Live browsers drop it immediately via {@code message_removed}.
         */
        public synchronized MessageRecord remove(String messageId, String actor, String note) {
            MessageRecord messageRecord = records.require(messageId);
            if (messageRecord.getState() != DeliveryState.DELIVERED) {
                throw DiscordException.conflict("NOT_DELIVERED",
                        "Only delivered messages can be removed. This one is " + messageRecord.getState().getLabel() + ".");
            }
            Channel channel = guildManager.getChannel(messageRecord.getChannelId());
            Message removed = channel == null ? null : channel.removeMessage(messageId);
            if (removed != null) messageRecord.setVisibleSnapshot(removed);

            String reason = noteOr(note, "it breaks the community guidelines");
            messageRecord.transition(DeliveryState.REMOVED, actor, "Removed by a moderator: " + reason);

            broadcast("message_removed", Json.obj().put("id", messageId).put("channelId", messageRecord.getChannelId()).toJson());
            audit.record(actor, "MESSAGE_REMOVED", messageId, reason);
            notifications.notify(messageRecord.getAuthorId(), "MESSAGE_REMOVED",
                    "Your message in #" + messageRecord.getChannelName() + " was removed by a moderator. Reason: " + reason
                            + ". You can appeal this once from My Messages.", messageId);
            return messageRecord;
        }

        /**
         * Makes a Blocked or Removed message visible again (overturned appeal or staff restore).
         * A previously removed message goes back to its original position; a blocked message that
         * was never shown is delivered now.
         */
        public synchronized MessageRecord reinstate(String messageId, String actor, String note) {
            MessageRecord messageRecord = records.require(messageId);
            DeliveryState before = messageRecord.getState();
            if (before != DeliveryState.REMOVED && before != DeliveryState.BLOCKED) {
                throw DiscordException.conflict("NOT_RESTORABLE",
                        "Only blocked or removed messages can be restored. This one is " + before.getLabel() + ".");
            }
            Channel channel = guildManager.getChannel(messageRecord.getChannelId());
            if (channel == null) throw DiscordException.notFound("The original channel no longer exists.");

            Message visible = messageRecord.getVisibleSnapshot();
            if (visible == null) {
                visible = new Message(messageRecord.getId(), messageRecord.getChannelId(), messageRecord.getAuthor(), messageRecord.getContent(), messageRecord.getAttachment(),
                        messageRecord.getCreatedAt(), null, MessageStatus.APPROVED, false);
            }
            channel.restoreMessage(visible);
            messageRecord.setVisibleSnapshot(visible);

            String reason = noteOr(note, "a moderator reviewed it again");
            messageRecord.transition(DeliveryState.DELIVERED, actor, "Restored: " + reason);

            broadcast("message_restored", visible.toJson());
            audit.record(actor, "MESSAGE_RESTORED", messageId, "from " + before + ": " + reason);
            notifications.notify(messageRecord.getAuthorId(), "MESSAGE_RESTORED",
                    "Your message in #" + messageRecord.getChannelName() + " is now visible again. " + reason, messageId);
            return messageRecord;
        }

        /**
         * Mirrors a review-queue decision (Approve / Reject) made through the existing
         * {@code MessageService} into the sender's status list and inbox.
         */
        public synchronized void onReviewResolved(ReviewItem item, String actor) {
            if (item == null) return;
            MessageRecord messageRecord = records.findByReviewId(item.getId()).orElse(null);
            if (messageRecord == null || messageRecord.getState() != DeliveryState.PENDING_REVIEW) return;

            String note = item.getReviewNote();
            if (item.isApproved()) {
                Channel channel = guildManager.getChannel(messageRecord.getChannelId());
                if (channel != null) messageRecord.setVisibleSnapshot(channel.findMessage(messageRecord.getId()));
                messageRecord.transition(DeliveryState.DELIVERED, actor, "Approved by a moderator and delivered.");
                notifications.notify(messageRecord.getAuthorId(), "REVIEW_APPROVED",
                        "Your held message in #" + messageRecord.getChannelName() + " was approved and delivered.", messageRecord.getId());
            } else if (item.isRejected()) {
                String reason = noteOr(note, "it breaks the community guidelines");
                messageRecord.transition(DeliveryState.BLOCKED, actor, "Blocked by a moderator: " + reason);
                notifications.notify(messageRecord.getAuthorId(), "REVIEW_REJECTED",
                        "Your held message in #" + messageRecord.getChannelName() + " was blocked by a moderator. Reason: " + reason
                                + ". You can appeal this once from My Messages.", messageRecord.getId());
            }
            audit.record(actor, "REVIEW_APPLIED_TO_DISCORD", messageRecord.getId(), item.getStatus());
        }

        private void broadcast(String event, String json) {
            if (broadcaster != null) broadcaster.broadcast(event, json);
        }

        private static String noteOr(String note, String fallback) {
            return note == null || note.isBlank() ? fallback : note.trim();
        }
    }

    // ============================================================================================
    // 2 of 6: CaseSource
    // where a case came from: automatic, user_report or staff_flag
    // ============================================================================================
    /**
     * Where a review case came from (SRS 3.3: "Case source (automatic, user_report, staff_flag)
     * is shown with evidence and final decision").
     *
     * Owner: Krishna Naduviledath Shijil (USER_REPORT). STAFF_FLAG is provided so Prudveeswar's
     * manual-flag feature (F19) can reuse the same case model.
     */
    public static enum CaseSource {
        AUTOMATIC("automatic"),
        USER_REPORT("user_report"),
        STAFF_FLAG("staff_flag");

        private final String wireName;

        CaseSource(String wireName) {
            this.wireName = wireName;
        }

        /** Lower-case name used in JSON, matching the wording in the SRS. */
        public String getWireName() {
            return wireName;
        }
    }

    // ============================================================================================
    // 3 of 6: ReportCase
    // one case about a delivered message, holding all its reports and the decision
    // ============================================================================================
    /**
     * A review case about a delivered message, opened by a User report (F18) or a staff flag (F19).
     * Several reports of the same message share one case (SRS 3.3 and U5 A1).
     *
     * Owner: Krishna Naduviledath Shijil (U5 Report Message).
     */
    public static class ReportCase implements Json.Jsonable {

        public enum Status {
            OPEN, ESCALATED, KEPT, REMOVED;

            public boolean isFinal() {
                return this == KEPT || this == REMOVED;
            }
        }

        /** One report inside a case. */
        public static final class Report {
            private final String reporterId;
            private final String reporterName;
            private final String reason;
            private final long at;

            Report(String reporterId, String reporterName, String reason) {
                this.reporterId = reporterId;
                this.reporterName = reporterName;
                this.reason = reason;
                this.at = System.currentTimeMillis();
            }

            public String getReporterId() { return reporterId; }
            public String getReason() { return reason; }
        }

        private final String id;
        private final String messageId;
        private final CaseSource source;
        private final long openedAt;
        private final List<Report> reports = new ArrayList<>();
        private Status status = Status.OPEN;
        private String handledBy;
        private String decisionNote;
        private String escalatedBy;
        private String escalationNote;
        private long updatedAt;

        ReportCase(String id, String messageId, CaseSource source) {
            this.id = id;
            this.messageId = messageId;
            this.source = source;
            this.openedAt = System.currentTimeMillis();
            this.updatedAt = openedAt;
        }

        public String getId() { return id; }
        public String getMessageId() { return messageId; }
        public CaseSource getSource() { return source; }
        public synchronized Status getStatus() { return status; }
        public synchronized String getHandledBy() { return handledBy; }

        public synchronized List<Report> getReports() {
            return Collections.unmodifiableList(new ArrayList<>(reports));
        }

        public synchronized boolean hasReportFrom(String userId) {
            for (Report r : reports) if (r.reporterId.equals(userId)) return true;
            return false;
        }

        synchronized void addReport(String reporterId, String reporterName, String reason) {
            reports.add(new Report(reporterId, reporterName, reason));
            updatedAt = System.currentTimeMillis();
        }

        synchronized void escalate(String actor, String note) {
            if (status != Status.OPEN) {
                throw DiscordException.conflict("ALREADY_HANDLED", "This case is already " + status.name().toLowerCase() + ".");
            }
            status = Status.ESCALATED;
            escalatedBy = actor;
            escalationNote = note;
            updatedAt = System.currentTimeMillis();
        }

        synchronized void close(Status finalStatus, String actor, String note) {
            if (status.isFinal()) {
                throw DiscordException.conflict("ALREADY_HANDLED",
                        "Another moderator already handled this case (" + handledBy + ").");
            }
            status = finalStatus;
            handledBy = actor;
            decisionNote = note;
            updatedAt = System.currentTimeMillis();
        }

        /** What a reporter sees about their own report: outcome only, never other reporters. */
        public synchronized String toReporterJson(String reporterId) {
            String myReason = null;
            for (Report r : reports) if (r.reporterId.equals(reporterId)) myReason = r.reason;
            String outcome;
            switch (status) {
                case KEPT: outcome = "Reviewed - the message did not break the guidelines and stays visible."; break;
                case REMOVED: outcome = "Reviewed - the message was removed. Thank you for reporting."; break;
                case ESCALATED: outcome = "Escalated to an administrator."; break;
                default: outcome = "Waiting for a moderator."; break;
            }
            return Json.obj()
                    .put("caseId", id)
                    .put("messageId", messageId)
                    .put("myReason", myReason)
                    .put("status", status.name())
                    .put("outcome", outcome)
                    .put("updatedAt", Instant.ofEpochMilli(updatedAt).toString())
                    .toJson();
        }

        /** Full case for staff screens: source, every report, escalation and decision. */
        @Override
        public synchronized String toJson() {
            List<Json.Raw> rs = new ArrayList<>();
            for (Report r : reports) {
                rs.add(Json.raw(Json.obj()
                        .put("reporterId", r.reporterId)
                        .put("reporterName", r.reporterName)
                        .put("reason", r.reason)
                        .put("at", Instant.ofEpochMilli(r.at).toString())
                        .toJson()));
            }
            return Json.obj()
                    .put("id", id)
                    .put("messageId", messageId)
                    .put("source", source.getWireName())
                    .put("status", status.name())
                    .put("reportCount", reports.size())
                    .put("reports", rs)
                    .put("openedAt", Instant.ofEpochMilli(openedAt).toString())
                    .put("updatedAt", Instant.ofEpochMilli(updatedAt).toString())
                    .put("escalatedBy", escalatedBy)
                    .put("escalationNote", escalationNote)
                    .put("handledBy", handledBy)
                    .put("decisionNote", decisionNote)
                    .toJson();
        }
    }

    // ============================================================================================
    // 4 of 6: ReportService
    // Report Message rules and the staff Keep / Remove / Escalate decision
    // ============================================================================================
    /**
     * Report Message (SRS F18, U5 steps 2-4 and A1) plus the messaging side of the staff decision
     * on a reported message (U4 / U11).
     *
     * <ul>
     *   <li>A User reports a delivered message with a reason; a {@code user_report} case is created.</li>
     *   <li>The message is NOT hidden automatically: it stays visible until a Moderator removes it.</li>
     *   <li>Further reports of the same message join the existing open case; one report per user.</li>
     *   <li>Users cannot report their own messages or AutoMod/system messages.</li>
     *   <li>Staff decide Keep / Remove / Escalate; escalated cases are finalised by an Admin.</li>
     *   <li>Reporters see the outcome of their reports.</li>
     * </ul>
     *
     * Owner: Krishna Naduviledath Shijil.
     */
    public static class ReportService {

        public static final int MIN_REASON = 3;
        public static final int MAX_REASON = 500;

        public enum Action { KEEP, REMOVE, ESCALATE }

        /** Result of a report: the case and whether it was attached to an existing one. */
        public static final class Outcome {
            public final ReportCase reportCase;
            public final boolean joinedExistingCase;

            Outcome(ReportCase reportCase, boolean joinedExistingCase) {
                this.reportCase = reportCase;
                this.joinedExistingCase = joinedExistingCase;
            }
        }

        private final MessageRecordStore records;
        private final GuildManager guildManager;
        private final StaffDecisionService staffDecisions;
        private final NotificationService notifications;
        private final EventBroadcaster broadcaster;
        private final AuditTrail audit;
        private final Map<String, ReportCase> cases = new ConcurrentHashMap<>();

        public ReportService(MessageRecordStore records, GuildManager guildManager, StaffDecisionService staffDecisions,
                             NotificationService notifications, EventBroadcaster broadcaster, AuditTrail audit) {
            this.records = records;
            this.guildManager = guildManager;
            this.staffDecisions = staffDecisions;
            this.notifications = notifications;
            this.broadcaster = broadcaster;
            this.audit = audit;
        }

        // -------------------------------------------------------------- user side

        public synchronized Outcome report(String messageId, String reporterId, String reporterName, String reason) {
            String r = reason == null ? "" : reason.trim();
            if (r.length() < MIN_REASON) {
                throw DiscordException.badRequest("REASON_REQUIRED", "Please give a short reason for the report.");
            }
            if (r.length() > MAX_REASON) {
                throw DiscordException.badRequest("REASON_TOO_LONG", "The reason can be at most " + MAX_REASON + " characters.");
            }

            MessageRecord messageRecord = findOrAdopt(messageId);
            if (messageRecord.getAuthorId().equals(reporterId)) {
                throw DiscordException.badRequest("OWN_MESSAGE", "You cannot report your own message.");
            }
            if (messageRecord.getState() != DeliveryState.DELIVERED) {
                throw DiscordException.conflict("NOT_DELIVERED", "Only delivered messages can be reported.");
            }

            ReportCase existing = openCaseFor(messageId);
            if (existing != null) {
                if (existing.hasReportFrom(reporterId)) {
                    throw DiscordException.conflict("ALREADY_REPORTED", "You have already reported this message.");
                }
                existing.addReport(reporterId, reporterName, r);
                audit.record(reporterName, "REPORT_ADDED_TO_CASE", existing.getId(), "message=" + messageId);
                publish("report_case_updated", existing);
                return new Outcome(existing, true);
            }

            ReportCase c = new ReportCase("case-" + UUID.randomUUID().toString().substring(0, 8), messageId, CaseSource.USER_REPORT);
            c.addReport(reporterId, reporterName, r);
            cases.put(c.getId(), c);
            audit.record(reporterName, "REPORT_CREATED", c.getId(), "message=" + messageId + " reason=" + r);
            publish("report_case_opened", c);
            return new Outcome(c, false);
        }

        /** Cases the given user has reported, newest first. */
        public List<String> reportsBy(String reporterId) {
            List<ReportCase> mine = new ArrayList<>();
            for (ReportCase c : cases.values()) if (c.hasReportFrom(reporterId)) mine.add(c);
            mine.sort(Comparator.comparing(ReportCase::getId));
            List<String> out = new ArrayList<>();
            for (ReportCase c : mine) out.add(c.toReporterJson(reporterId));
            return out;
        }

        // ------------------------------------------------------------- staff side

        /** Staff flag of a delivered message (F19). Exposed for the dashboard owner to call. */
        public synchronized ReportCase openStaffFlag(String messageId, String staffId, String staffName, String reason) {
            MessageRecord messageRecord = findOrAdopt(messageId);
            if (messageRecord.getState() != DeliveryState.DELIVERED) {
                throw DiscordException.conflict("NOT_DELIVERED", "Only delivered messages can be flagged.");
            }
            ReportCase existing = openCaseFor(messageId);
            if (existing != null) return existing;
            ReportCase c = new ReportCase("case-" + UUID.randomUUID().toString().substring(0, 8), messageId, CaseSource.STAFF_FLAG);
            c.addReport(staffId, staffName, reason == null ? "Flagged by staff" : reason);
            cases.put(c.getId(), c);
            audit.record(staffName, "STAFF_FLAG_CREATED", c.getId(), "message=" + messageId);
            publish("report_case_opened", c);
            return c;
        }

        /**
         * Applies a staff decision to a case.
         *
         * @param actorIsAdmin escalated cases may only be finalised by an Admin
         */
        public synchronized ReportCase decide(String caseId, Action action, String actor, boolean actorIsAdmin, String note) {
            ReportCase c = cases.get(caseId);
            if (c == null) throw DiscordException.notFound("Case not found: " + caseId);
            if (action == null) throw DiscordException.badRequest("INVALID_ACTION", "Action must be KEEP, REMOVE or ESCALATE.");
            if (c.getStatus().isFinal()) {
                throw DiscordException.conflict("ALREADY_HANDLED",
                        "Another moderator already handled this case (" + c.getHandledBy() + "). Refresh the queue.");
            }

            switch (action) {
                case ESCALATE:
                    if (note == null || note.isBlank()) {
                        throw DiscordException.badRequest("NOTE_REQUIRED", "Enter a note explaining why the case is escalated.");
                    }
                    c.escalate(actor, note.trim());
                    audit.record(actor, "CASE_ESCALATED", caseId, note.trim());
                    break;
                case KEEP:
                case REMOVE:
                    if (c.getStatus() == ReportCase.Status.ESCALATED && !actorIsAdmin) {
                        throw DiscordException.forbidden("This case was escalated. Only an Admin can make the final decision.");
                    }
                    if (action == Action.REMOVE) {
                        MessageRecord messageRecord = records.require(c.getMessageId());
                        if (messageRecord.getState() == DeliveryState.DELIVERED) {
                            staffDecisions.remove(c.getMessageId(), actor, note);
                        }
                        c.close(ReportCase.Status.REMOVED, actor, note);
                    } else {
                        c.close(ReportCase.Status.KEPT, actor, note);
                    }
                    audit.record(actor, "CASE_" + action.name(), caseId, note == null ? "" : note);
                    notifyReporters(c);
                    break;
                default:
                    break;
            }
            publish("report_case_updated", c);
            return c;
        }

        public List<ReportCase> list(String filter) {
            List<ReportCase> out = new ArrayList<>();
            for (ReportCase c : cases.values()) {
                ReportCase.Status s = c.getStatus();
                boolean keep;
                if (filter == null || filter.isBlank() || "OPEN".equalsIgnoreCase(filter)) keep = s == ReportCase.Status.OPEN;
                else if ("ESCALATED".equalsIgnoreCase(filter)) keep = s == ReportCase.Status.ESCALATED;
                else if ("ACTIVE".equalsIgnoreCase(filter)) keep = !s.isFinal();
                else if ("RESOLVED".equalsIgnoreCase(filter)) keep = s.isFinal();
                else keep = true;
                if (keep) out.add(c);
            }
            out.sort(Comparator.comparing(ReportCase::getId));
            return out;
        }

        /** Case JSON enriched with the reported message for staff screens. */
        public String staffJson(ReportCase c) {
            String msg = records.find(c.getMessageId()).map(MessageRecord::toStaffJson).orElse("null");
            return Json.obj().put("case", c).put("message", Json.raw(msg)).toJson();
        }

        // ---------------------------------------------------------------- helpers

        private ReportCase openCaseFor(String messageId) {
            for (ReportCase c : cases.values()) {
                if (c.getMessageId().equals(messageId) && !c.getStatus().isFinal()) return c;
            }
            return null;
        }

        /**
         * Messages posted before these Discord features existed (e.g. the seeded welcome posts) are
         * not in the records yet; they are adopted on first report so they can be handled like any other.
         */
        private MessageRecord findOrAdopt(String messageId) {
            MessageRecord messageRecord = records.find(messageId).orElse(null);
            if (messageRecord != null) return messageRecord;
            for (Channel ch : guildManager.getChannels()) {
                Message m = ch.findMessage(messageId);
                if (m != null) {
                    if (m.isSystem() || (m.getAuthor() != null && m.getAuthor().isBot())) {
                        throw DiscordException.badRequest("SYSTEM_MESSAGE", "AutoMod and system messages cannot be reported.");
                    }
                    MessageRecord adopted = new MessageRecord(m.getId(), ch.getId(), ch.getName(), m.getAuthor(),
                            m.getContent(), m.getAttachment(), m.getTimestamp(), DeliveryState.DELIVERED,
                            "Delivered", "system");
                    adopted.setVisibleSnapshot(m);
                    return records.add(adopted);
                }
            }
            throw DiscordException.notFound("Message not found or no longer visible.");
        }

        private void notifyReporters(ReportCase c) {
            for (ReportCase.Report r : c.getReports()) {
                String text = c.getStatus() == ReportCase.Status.REMOVED
                        ? "A message you reported was reviewed and removed. Thank you for helping keep the chat safe."
                        : "A message you reported was reviewed. It does not break the guidelines and stays visible.";
                notifications.notify(r.getReporterId(), "REPORT_OUTCOME", text, c.getId());
            }
        }

        private void publish(String event, ReportCase c) {
            if (broadcaster != null) {
                // Staff screens refresh on this; it carries no message text or reporter identity.
                broadcaster.broadcast(event, Json.obj().put("caseId", c.getId()).put("status", c.getStatus().name()).toJson());
            }
        }
    }

    // ============================================================================================
    // 5 of 6: Appeal
    // one appeal: Submitted -> Under Review -> Upheld or Overturned
    // ============================================================================================
    /**
     * A user's one-time request to re-examine a Blocked/Removed message or a trust penalty
     * (SRS F13, U6). State changes only through the methods below:
     * <pre>
     *   SUBMITTED --startReview--> UNDER_REVIEW
     *   SUBMITTED | UNDER_REVIEW --uphold--> UPHELD      (decision stays)
     *   SUBMITTED | UNDER_REVIEW --overturn--> OVERTURNED (item approved / penalty lifted)
     * </pre>
     *
     * Owner: Krishna Naduviledath Shijil (appeal form, submission, status display).
     * Resolution rules (U7) are Ishan's; he drives {@link #startReview}, {@link #uphold}, {@link #overturn}.
     */
    public static class Appeal implements Json.Jsonable {

        public enum State {
            SUBMITTED("Submitted"),
            UNDER_REVIEW("Under Review"),
            UPHELD("Upheld"),
            OVERTURNED("Overturned");

            private final String label;

            State(String label) { this.label = label; }

            public String getLabel() { return label; }

            public boolean isFinal() { return this == UPHELD || this == OVERTURNED; }
        }

        public enum TargetType {
            /** A Blocked or Removed message. targetId = message id. */
            MESSAGE,
            /** A mute or probation. targetId = penalty id. */
            PENALTY
        }

        private final String id;
        private final TargetType targetType;
        private final String targetId;
        private final String userId;
        private final String userName;
        private final String reason;
        private final String originalDecisionBy;
        private final String targetSummary;
        private final long submittedAt;

        private State state = State.SUBMITTED;
        private String reviewer;
        private String resolutionNote;
        private long resolvedAt;

        Appeal(String id, TargetType targetType, String targetId, String userId, String userName,
               String reason, String originalDecisionBy, String targetSummary) {
            this.id = id;
            this.targetType = targetType;
            this.targetId = targetId;
            this.userId = userId;
            this.userName = userName;
            this.reason = reason;
            this.originalDecisionBy = originalDecisionBy;
            this.targetSummary = targetSummary;
            this.submittedAt = System.currentTimeMillis();
        }

        public String getId() { return id; }
        public TargetType getTargetType() { return targetType; }
        public String getTargetId() { return targetId; }
        public String getUserId() { return userId; }
        public String getOriginalDecisionBy() { return originalDecisionBy; }
        public synchronized State getState() { return state; }

        synchronized void startReview(String moderator) {
            if (state != State.SUBMITTED) {
                throw DiscordException.conflict("APPEAL_NOT_SUBMITTED", "This appeal is already " + state.getLabel() + ".");
            }
            state = State.UNDER_REVIEW;
            reviewer = moderator;
        }

        synchronized void uphold(String moderator, String note) {
            finish(State.UPHELD, moderator, note);
        }

        synchronized void overturn(String moderator, String note) {
            finish(State.OVERTURNED, moderator, note);
        }

        private void finish(State end, String moderator, String note) {
            if (state.isFinal()) {
                throw DiscordException.conflict("APPEAL_CLOSED", "This appeal was already resolved (" + state.getLabel() + ").");
            }
            state = end;
            reviewer = moderator;
            resolutionNote = note;
            resolvedAt = System.currentTimeMillis();
        }

        /** View shown to the user in the messaging portal. */
        @Override
        public synchronized String toJson() {
            return Json.obj()
                    .put("id", id)
                    .put("targetType", targetType.name())
                    .put("targetId", targetId)
                    .put("targetSummary", targetSummary)
                    .put("reason", reason)
                    .put("state", state.name())
                    .put("stateLabel", state.getLabel())
                    .put("submittedAt", Instant.ofEpochMilli(submittedAt).toString())
                    .put("resolvedAt", resolvedAt == 0 ? null : Instant.ofEpochMilli(resolvedAt).toString())
                    .put("resolutionNote", state.isFinal() ? resolutionNote : null)
                    .toJson();
        }

        /** View for staff: adds the user, the original decision maker and the reviewer. */
        public synchronized String toStaffJson() {
            return Json.obj()
                    .put("appeal", Json.raw(toJson()))
                    .put("userId", userId)
                    .put("userName", userName)
                    .put("originalDecisionBy", originalDecisionBy)
                    .put("reviewer", reviewer)
                    .put("resolutionNote", resolutionNote)
                    .toJson();
        }
    }

    // ============================================================================================
    // 6 of 6: AppealService
    // Submit Appeal rules (once, with a reason) and the staff decision on it
    // ============================================================================================
    /**
     * Submit Appeal (SRS F13 / U6) and the bridge to Resolve Appeal (U7).
     *
     * User side (Krishna):
     * <ul>
     *   <li>Appeal a Blocked or Removed message, or an active mute/probation, exactly once (E1).</li>
     *   <li>A non-empty explanation is required (E2); 10 to 1000 characters.</li>
     *   <li>Only the owner of the message / penalty can appeal it.</li>
     *   <li>The appeal starts in Submitted and its state is shown in the Discord platform.</li>
     * </ul>
     * Staff side (rules owned by Ishan, enforcement by Krishna):
     * <ul>
     *   <li>A moderator who made the original decision cannot resolve the appeal (U7 E1).</li>
     *   <li>Overturned message appeals restore / deliver the message; overturned penalty appeals
     *       lift the mute and probation. All reversals are logged and the user is notified.</li>
     * </ul>
     *
     * Owner: Krishna Naduviledath Shijil.
     */
    public static class AppealService {

        public static final int MIN_REASON = 10;
        public static final int MAX_REASON = 1000;

        public enum Action { START_REVIEW, UPHOLD, OVERTURN }

        private final MessageRecordStore records;
        private final MuteAndRateLimitService restrictions;
        private final StaffDecisionService staffDecisions;
        private final NotificationService notifications;
        private final EventBroadcaster broadcaster;
        private final AuditTrail audit;
        private final Map<String, Appeal> appeals = new ConcurrentHashMap<>();
        /** Penalty ids that have already been appealed (one appeal per penalty). */
        private final Set<String> appealedPenalties = ConcurrentHashMap.newKeySet();

        public AppealService(MessageRecordStore records, MuteAndRateLimitService restrictions, StaffDecisionService staffDecisions,
                             NotificationService notifications, EventBroadcaster broadcaster, AuditTrail audit) {
            this.records = records;
            this.restrictions = restrictions;
            this.staffDecisions = staffDecisions;
            this.notifications = notifications;
            this.broadcaster = broadcaster;
            this.audit = audit;
        }

        // -------------------------------------------------------------- user side

        public synchronized Appeal submit(String userId, String userName, Appeal.TargetType type, String targetId, String reason) {
            if (type == null) throw DiscordException.badRequest("INVALID_TARGET", "Choose what you are appealing (MESSAGE or PENALTY).");
            if (targetId == null || targetId.isBlank()) throw DiscordException.badRequest("INVALID_TARGET", "Missing item to appeal.");
            String r = reason == null ? "" : reason.trim();
            if (r.isEmpty()) {
                throw DiscordException.badRequest("REASON_REQUIRED", "Please explain why the decision should be reconsidered.");
            }
            if (r.length() < MIN_REASON) {
                throw DiscordException.badRequest("REASON_TOO_SHORT", "Please write at least " + MIN_REASON + " characters.");
            }
            if (r.length() > MAX_REASON) {
                throw DiscordException.badRequest("REASON_TOO_LONG", "The explanation can be at most " + MAX_REASON + " characters.");
            }

            String id = "apl-" + UUID.randomUUID().toString().substring(0, 8);
            Appeal appeal;
            if (type == Appeal.TargetType.MESSAGE) {
                MessageRecord messageRecord = records.require(targetId);
                if (!messageRecord.getAuthorId().equals(userId)) throw DiscordException.forbidden("You can only appeal your own messages.");
                if (messageRecord.getAppealId() != null) {
                    throw DiscordException.conflict("ALREADY_APPEALED", "This message has already been appealed once.");
                }
                if (!messageRecord.getState().isAppealable()) {
                    throw DiscordException.conflict("NOT_APPEALABLE",
                            "Only Blocked or Removed messages can be appealed. This one is " + messageRecord.getState().getLabel() + ".");
                }
                appeal = new Appeal(id, type, targetId, userId, userName, r, messageRecord.getLastDecisionBy(),
                        messageRecord.getState().getLabel() + " message in #" + messageRecord.getChannelName() + ": \"" + messageRecord.preview() + "\"");
                messageRecord.linkAppeal(id);
            } else {
                if (appealedPenalties.contains(targetId)) {
                    throw DiscordException.conflict("ALREADY_APPEALED", "This penalty has already been appealed once.");
                }
                if (!restrictions.isActivePenalty(userId, targetId)) {
                    throw DiscordException.conflict("NOT_APPEALABLE", "There is no active penalty with this id on your account.");
                }
                String decidedBy = restrictions.find(userId).map(MuteAndRateLimitService.Restriction::getMutedBy).orElse("system");
                appeal = new Appeal(id, type, targetId, userId, userName, r, decidedBy, "Account restriction (mute / probation)");
                appealedPenalties.add(targetId);
            }

            appeals.put(id, appeal);
            audit.record(userName, "APPEAL_SUBMITTED", id, type + " " + targetId);
            notifications.notify(userId, "APPEAL_SUBMITTED", "Your appeal was submitted. A moderator will review it.", id);
            publish(appeal);
            return appeal;
        }

        public List<Appeal> forUser(String userId) {
            List<Appeal> out = new ArrayList<>();
            for (Appeal a : appeals.values()) if (a.getUserId().equals(userId)) out.add(a);
            out.sort(Comparator.comparing(Appeal::getId));
            return out;
        }

        // ------------------------------------------------------------- staff side

        public synchronized Appeal decide(String appealId, Action action, String moderator, String note) {
            Appeal a = appeals.get(appealId);
            if (a == null) throw DiscordException.notFound("Appeal not found: " + appealId);
            if (action == null) throw DiscordException.badRequest("INVALID_ACTION", "Action must be START_REVIEW, UPHOLD or OVERTURN.");
            if (a.getState().isFinal()) {
                throw DiscordException.conflict("APPEAL_CLOSED", "This appeal was already resolved (" + a.getState().getLabel() + ").");
            }

            if (moderator != null && moderator.equalsIgnoreCase(a.getOriginalDecisionBy())) {
                throw DiscordException.forbidden("You made the original decision. A different moderator must review this appeal.");
            }

            switch (action) {
                case START_REVIEW:
                    a.startReview(moderator);
                    notifications.notify(a.getUserId(), "APPEAL_UNDER_REVIEW", "A moderator is now reviewing your appeal.", a.getId());
                    break;
                case UPHOLD:
                    requireNote(note);
                    a.uphold(moderator, note.trim());
                    notifications.notify(a.getUserId(), "APPEAL_UPHELD",
                            "Your appeal was reviewed and the original decision stays. Note: " + note.trim(), a.getId());
                    break;
                case OVERTURN:
                    requireNote(note);
                    if (a.getTargetType() == Appeal.TargetType.MESSAGE) {
                        staffDecisions.reinstate(a.getTargetId(), moderator, "your appeal was accepted");
                    } else {
                        restrictions.pardon(a.getUserId(), moderator, "Appeal overturned: " + note.trim());
                    }
                    a.overturn(moderator, note.trim());
                    notifications.notify(a.getUserId(), "APPEAL_OVERTURNED",
                            "Your appeal was accepted and the decision was reversed. Note: " + note.trim(), a.getId());
                    break;
                default:
                    break;
            }
            audit.record(moderator, "APPEAL_" + action.name(), appealId, note == null ? "" : note);
            publish(a);
            return a;
        }

        public List<Appeal> list(String filter) {
            List<Appeal> out = new ArrayList<>();
            for (Appeal a : appeals.values()) {
                boolean keep = filter == null || filter.isBlank() || "ALL".equalsIgnoreCase(filter)
                        || ("OPEN".equalsIgnoreCase(filter) && !a.getState().isFinal())
                        || a.getState().name().equalsIgnoreCase(filter);
                if (keep) out.add(a);
            }
            out.sort(Comparator.comparing(Appeal::getId));
            return out;
        }

        private static void requireNote(String note) {
            if (note == null || note.isBlank()) {
                throw DiscordException.badRequest("NOTE_REQUIRED", "Record a reason for this decision.");
            }
        }

        private void publish(Appeal a) {
            if (broadcaster != null) {
                broadcaster.broadcast("appeal_updated", Json.obj().put("appealId", a.getId()).put("state", a.getState().name()).toJson());
            }
        }
    }
}
