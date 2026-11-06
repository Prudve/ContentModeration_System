package com.conmod.chat.messaging;

import com.conmod.chat.auth.UserAccounts.Account;
import com.conmod.chat.auth.UserAccounts.Role;
import com.conmod.chat.messaging.ChatModeration.*;
import com.conmod.chat.messaging.ChatPlatform.*;
import com.conmod.chat.model.Channel;
import com.conmod.chat.model.ChannelType;
import com.conmod.chat.model.ContentAttachment;
import com.conmod.chat.model.Message;
import com.conmod.chat.model.MessageStatus;
import com.conmod.chat.model.ModerationCategory;
import com.conmod.chat.model.ModerationVerdict;
import com.conmod.chat.model.ReviewItem;
import com.conmod.chat.model.User;
import com.conmod.chat.service.EventBroadcaster;
import com.conmod.chat.service.GuildManager;
import com.conmod.chat.service.MessagePostingResult;
import com.conmod.chat.service.MessageService;
import com.conmod.chat.service.SupabaseGateway;
import com.conmod.chat.util.WebHelpers.AuditTrail;
import com.conmod.chat.util.WebHelpers.HttpStatusException;
import com.conmod.chat.util.WebHelpers.Json;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.LongSupplier;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/*
 * READ ME FIRST - ChatMessages.java
 * ------------------------------------------------------------
 * Sending messages on Chat and tracking what happened to each one.
 *
 * When you press Send, SendMessageService checks your message, asks the existing moderation code
 * for a decision, and records the result as a MessageRecord with a status the user can see:
 * Delivered, Pending Review, Blocked or Removed. It also handles image uploads, mutes,
 * the rate limit and the user's notification inbox.
 *
 * SRS: U2 Send Message, U5 View Message Status (SRS F2, F12, F22)
 *
 * Classes in this file, in reading order (each is a normal class, nested to keep the file count low):
 *   1. ChatException           error for chat rule problems (empty message, muted, already appealed...)
 *   2. DeliveryState              the four statuses and which status changes are allowed
 *   3. FriendlyReasons            turns the moderation verdict into a plain reason with no model scores
 *   4. MessageRecord              what happened to one message: status, reason, history, links to review/appeal
 *   5. MessageRecordStore         all MessageRecords; answers "show me my messages" with a status filter
 *   6. ImageUploadService         accepts only real PNG/JPG files up to 5 MB, owned by the uploader
 *   7. MuteAndRateLimitService    stops muted users and users sending too fast; shows mute/probation notices
 *   8. NotificationService        private inbox per user ("your message was removed", "appeal accepted"...)
 *   9. SendMessageService         the Send button: validate -> mute check -> moderation -> record -> reply
 *
 * How it connects: SendMessageService wraps the existing MessageService (unchanged). ChatModeration changes the
 * statuses later when staff decide.
 *
 * Owner: Engineering Team (Group 7).
 */
public final class ChatMessages {

    private ChatMessages() {
        // Only a container for the classes below; never instantiated.
    }

    // ============================================================================================
    // 1 of 9: ChatException
    // error for chat rule problems (empty message, muted, already appealed...)
    // ============================================================================================
    /**
     * Custom exception for Chat-side rule violations (invalid input, mute, duplicate appeal,
     * already-handled case...). Carries the HTTP status and a machine-readable code so the
     * route layer can answer consistently and the UI can show a clear message (SRS 5.1).
     *
     * Owner: Engineering Team.
     */
    public static class ChatException extends RuntimeException implements HttpStatusException {

        private static final long serialVersionUID = 1L;

        private final int httpStatus;
        private final String code;

        public ChatException(int httpStatus, String code, String message) {
            super(message);
            this.httpStatus = httpStatus;
            this.code = code;
        }

        @Override
        public int getHttpStatus() {
            return httpStatus;
        }

        @Override
        public String getCode() {
            return code;
        }

        // Convenience factories for the common cases.
        public static ChatException badRequest(String code, String message) {
            return new ChatException(400, code, message);
        }

        public static ChatException notFound(String message) {
            return new ChatException(404, "NOT_FOUND", message);
        }

        public static ChatException forbidden(String message) {
            return new ChatException(403, "FORBIDDEN", message);
        }

        public static ChatException conflict(String code, String message) {
            return new ChatException(409, code, message);
        }
    }

    // ============================================================================================
    // 2 of 9: DeliveryState
    // the four statuses and which status changes are allowed
    // ============================================================================================
    /**
     * User-facing delivery status of a message (SRS U2 postconditions, U5 basic flow):
     * Delivered, Pending Review, Blocked or Removed.
     *
     * The allowed transitions form a small state machine so an illegal change (for example
     * showing a held message as delivered before a human decision) is impossible:
     * <pre>
     *   PENDING_REVIEW --approve--> DELIVERED
     *   PENDING_REVIEW --reject---> BLOCKED
     *   DELIVERED -----remove----> REMOVED
     *   REMOVED   -----restore---> DELIVERED   (overturned appeal / staff restore)
     *   BLOCKED   -----overturn--> DELIVERED   (overturned appeal)
     * </pre>
     *
     * Owner: Engineering Team (U2 delivery state handling, U5 statuses).
     */
    public static enum DeliveryState {
        DELIVERED("Delivered", "Visible to everyone in the channel."),
        PENDING_REVIEW("Pending Review", "Held for a moderator. Not visible to others yet."),
        BLOCKED("Blocked", "Not sent. You can appeal once."),
        REMOVED("Removed", "Removed by a moderator after delivery. You can appeal once.");

        private final String label;
        private final String explanation;

        DeliveryState(String label, String explanation) {
            this.label = label;
            this.explanation = explanation;
        }

        public String getLabel() {
            return label;
        }

        public String getExplanation() {
            return explanation;
        }

        /** States a User may appeal from (SRS U6 precondition: Rejected or Removed). */
        public boolean isAppealable() {
            return this == BLOCKED || this == REMOVED;
        }

        public Set<DeliveryState> allowedNext() {
            switch (this) {
                case PENDING_REVIEW: return EnumSet.of(DELIVERED, BLOCKED);
                case DELIVERED: return EnumSet.of(REMOVED);
                case REMOVED: return EnumSet.of(DELIVERED);
                case BLOCKED: return EnumSet.of(DELIVERED);
                default: return EnumSet.noneOf(DeliveryState.class);
            }
        }

        public boolean canMoveTo(DeliveryState next) {
            return allowedNext().contains(next);
        }

        public static DeliveryState parse(String value) {
            if (value == null || value.isBlank() || "ALL".equalsIgnoreCase(value)) return null;
            for (DeliveryState s : values()) {
                if (s.name().equalsIgnoreCase(value.trim()) || s.label.equalsIgnoreCase(value.trim())) return s;
            }
            throw ChatException.badRequest("INVALID_STATUS",
                    "Unknown status filter. Use ALL, DELIVERED, PENDING_REVIEW, BLOCKED or REMOVED.");
        }
    }

    // ============================================================================================
    // 3 of 9: FriendlyReasons
    // turns the moderation verdict into a plain reason with no model scores
    // ============================================================================================
    /**
     * Converts an internal {@link ModerationVerdict} into a short reason that is safe to show the
     * sender. Model scores, thresholds and tier names stay on the staff side
     * (SRS U2 postconditions and U5 notes: "Safe reasons are visible to the User; internal model
     * scores are restricted to the dashboard").
     *
     * Owner: Engineering Team (U2 user-facing errors, U5 statuses).
     */
    public static final class FriendlyReasons {

        public static final String CHECK_UNAVAILABLE =
                "the automatic check could not be completed, so a moderator will look at it";

        private FriendlyReasons() {}

        public static String describe(ModerationVerdict verdict) {
            if (verdict == null) return CHECK_UNAVAILABLE;
            if (verdict.isAccept()) return "no problems found";

            if (looksLikeScam(verdict)) {
                return "it looks like spam, a scam or a phishing link";
            }

            List<String> parts = new ArrayList<>();
            for (Map.Entry<ModerationCategory, Double> e : verdict.getScores().entrySet()) {
                if (e.getValue() != null && e.getValue() >= e.getKey().getReviewThreshold()) {
                    parts.add(phrase(e.getKey()));
                }
            }
            if (parts.isEmpty()) {
                return verdict.isBlocked()
                        ? "it breaks the community guidelines"
                        : "it may break the community guidelines";
            }
            return "it may contain " + join(parts);
        }

        private static boolean looksLikeScam(ModerationVerdict v) {
            String tier = v.getEvaluatedTier() == null ? "" : v.getEvaluatedTier().toLowerCase();
            String details = v.getViolationDetails() == null ? "" : v.getViolationDetails().toLowerCase();
            if (details.contains("phishing") || details.contains("scam") || details.contains("fast-path")
                    || details.contains("fast path")) {
                return true;
            }
            for (String r : v.getReasons()) {
                String lr = r.toLowerCase();
                if (lr.contains("phish") || lr.contains("scam") || lr.contains("url") || lr.contains("shortener")) {
                    return true;
                }
            }
            return "tier1".equals(tier) && !v.getReasons().isEmpty() && v.isBlocked();
        }

        private static String phrase(ModerationCategory c) {
            switch (c) {
                case TOXIC: return "toxic or abusive language";
                case THREAT: return "threatening language";
                case INSULT: return "insulting language";
                case IDENTITY_HATE: return "hateful language about a group or identity";
                default: return "content against the guidelines";
            }
        }

        private static String join(List<String> parts) {
            if (parts.size() == 1) return parts.get(0);
            return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.get(parts.size() - 1);
        }
    }

    // ============================================================================================
    // 4 of 9: MessageRecord
    // what happened to one message: status, reason, history, links to review/appeal
    // ============================================================================================
    /**
     * The Chat platform's record of one message the user sent, whatever happened to it.
     *
     * The existing {@code Channel} only stores messages that are visible; blocked or held
     * messages disappear from it. A MessageRecord keeps every message (including blocked ones)
     * with its current {@link DeliveryState}, the safe reason shown to the sender, links to the
     * review item / report case / appeal, and a full history of state changes.
     *
     * State is private and only changes through {@link #transition}, which enforces the
     * state machine in {@link DeliveryState} (encapsulation, SRS 5.1).
     *
     * Owner: Engineering Team (U2 conversation/message storage, U5).
     */
    public static class MessageRecord implements Json.Jsonable {

        /** One entry in the message's status history. */
        public static final class StateChange implements Json.Jsonable {
            private final long at;
            private final DeliveryState from;
            private final DeliveryState to;
            private final String actor;
            private final String note;

            StateChange(long at, DeliveryState from, DeliveryState to, String actor, String note) {
                this.at = at;
                this.from = from;
                this.to = to;
                this.actor = actor;
                this.note = note;
            }

            public DeliveryState getTo() { return to; }
            public String getActor() { return actor; }

            @Override
            public String toJson() {
                return Json.obj()
                        .put("at", Instant.ofEpochMilli(at).toString())
                        .put("from", from == null ? null : from.name())
                        .put("to", to.name())
                        .put("actor", actor)
                        .put("note", note)
                        .toJson();
            }
        }

        private final String id;
        private final String channelId;
        private final String channelName;
        private final User author;
        private final String content;
        private final ContentAttachment attachment;
        private final long createdAt;
        // Staff-only details: never included in toJson() sent to ordinary users.
        private ModerationVerdict moderationVerdict;

        private DeliveryState state;
        private String userReason;
        private String reviewId;
        private String lastDecisionBy;
        private Message visibleSnapshot;
        private String appealId;
        private long updatedAt;
        private final List<StateChange> history = new ArrayList<>();

        public MessageRecord(String id, String channelId, String channelName, User author,
                              String content, ContentAttachment attachment, long createdAt,
                              DeliveryState initialState, String userReason, String decidedBy) {
            this.id = id;
            this.channelId = channelId;
            this.channelName = channelName;
            this.author = author;
            this.content = content == null ? "" : content;
            this.attachment = attachment;
            this.createdAt = createdAt;
            this.state = initialState;
            this.userReason = userReason;
            this.lastDecisionBy = decidedBy;
            this.updatedAt = createdAt;
            history.add(new StateChange(createdAt, null, initialState, decidedBy, userReason));
        }

        // ---------------------------------------------------------------- getters

        public String getId() { return id; }
        public String getChannelId() { return channelId; }
        public String getChannelName() { return channelName; }
        public User getAuthor() { return author; }
        public String getAuthorId() { return author.getId(); }
        public String getAuthorName() { return author.getUsername(); }
        public String getContent() { return content; }
        public ContentAttachment getAttachment() { return attachment; }
        public long getCreatedAt() { return createdAt; }
        public synchronized DeliveryState getState() { return state; }
        public synchronized String getUserReason() { return userReason; }
        public synchronized String getReviewId() { return reviewId; }
        public synchronized String getLastDecisionBy() { return lastDecisionBy; }
        public synchronized Message getVisibleSnapshot() { return visibleSnapshot; }
        public synchronized String getAppealId() { return appealId; }
        public synchronized long getUpdatedAt() { return updatedAt; }
        public synchronized void setModerationVerdict(ModerationVerdict verdict) { this.moderationVerdict = verdict; }
        public synchronized ModerationVerdict getModerationVerdict() { return moderationVerdict; }

        public synchronized List<StateChange> getHistory() {
            return Collections.unmodifiableList(new ArrayList<>(history));
        }

        // ---------------------------------------------------------------- mutators

        /**
         * Moves the message to a new state, recording who did it and why.
         *
         * @throws ChatException 409 if the change is not allowed from the current state
         */
        public synchronized void transition(DeliveryState next, String actor, String note) {
            if (!state.canMoveTo(next)) {
                throw ChatException.conflict("ILLEGAL_STATE_CHANGE",
                        "Message " + id + " is " + state.getLabel() + " and cannot become " + next.getLabel() + ".");
            }
            long now = System.currentTimeMillis();
            history.add(new StateChange(now, state, next, actor, note));
            state = next;
            updatedAt = now;
            lastDecisionBy = actor;
            if (note != null && !note.isBlank()) {
                userReason = note;
            }
        }

        synchronized void linkReview(String reviewId) { this.reviewId = reviewId; }
        synchronized void setVisibleSnapshot(Message m) { this.visibleSnapshot = m; }

        synchronized void linkAppeal(String appealId) {
            if (this.appealId != null) {
                throw ChatException.conflict("ALREADY_APPEALED", "This message has already been appealed once.");
            }
            this.appealId = appealId;
        }

        /** Preview text used in lists (first 140 characters). */
        public String preview() {
            String c = content.replace('\n', ' ');
            return c.length() > 140 ? c.substring(0, 137) + "..." : c;
        }

        /** JSON for the author's own "My Messages" view (no model scores). */
        @Override
        public synchronized String toJson() {
            return Json.obj()
                    .put("id", id)
                    .put("channelId", channelId)
                    .put("channelName", channelName)
                    .put("content", content)
                    .put("preview", preview())
                    .put("hasAttachment", attachment != null)
                    .put("attachmentUrl", attachment != null && state == DeliveryState.DELIVERED ? attachment.getUrl() : null)
                    .put("state", state.name())
                    .put("stateLabel", state.getLabel())
                    .put("stateExplanation", state.getExplanation())
                    .put("reason", userReason)
                    .put("createdAt", Instant.ofEpochMilli(createdAt).toString())
                    .put("updatedAt", Instant.ofEpochMilli(updatedAt).toString())
                    .put("canAppeal", state.isAppealable() && appealId == null)
                    .put("appealId", appealId)
                    .toJson();
        }

        /** JSON for staff screens: adds author, review link, decision maker and full history. */
        public synchronized String toStaffJson() {
            return Json.obj()
                    .put("id", id)
                    .put("channelId", channelId)
                    .put("channelName", channelName)
                    .put("authorId", author.getId())
                    .put("authorName", author.getUsername())
                    .put("content", content)
                    .put("attachmentUrl", attachment == null ? null : attachment.getUrl())
                    .put("createdAt", Instant.ofEpochMilli(createdAt).toString())
                    .put("updatedAt", Instant.ofEpochMilli(updatedAt).toString())
                    .put("verdict", moderationVerdict == null ? null : Json.raw(moderationVerdict.toJson()))
                    .put("state", state.name())
                    .put("reason", userReason)
                    .put("reviewId", reviewId)
                    .put("lastDecisionBy", lastDecisionBy)
                    .put("appealId", appealId)
                    .put("history", new ArrayList<>(history))
                    .toJson();
        }
    }

    // ============================================================================================
    // 5 of 9: MessageRecordStore
    // all MessageRecords; answers "show me my messages" with a status filter
    // ============================================================================================
    /**
     * Thread-safe store of {@link MessageRecord}s, indexed by message id and by review id.
     * This is the single source of truth for "what happened to my message" (SRS U5).
     *
     * Owner: Engineering Team (U2 message storage, U5).
     */
    public static class MessageRecordStore {

        private final Map<String, MessageRecord> byId = new ConcurrentHashMap<>();
        private final Map<String, String> reviewToMessage = new ConcurrentHashMap<>();

        public MessageRecord add(MessageRecord m) {
            MessageRecord existing = byId.putIfAbsent(m.getId(), m);
            return existing != null ? existing : m;
        }

        public Optional<MessageRecord> find(String messageId) {
            return Optional.ofNullable(messageId == null ? null : byId.get(messageId));
        }

        public MessageRecord require(String messageId) {
            return find(messageId).orElseThrow(() -> ChatException.notFound("Message not found: " + messageId));
        }

        public void linkReview(MessageRecord m, String reviewId) {
            if (reviewId == null) return;
            m.linkReview(reviewId);
            reviewToMessage.put(reviewId, m.getId());
        }

        public Optional<MessageRecord> findByReviewId(String reviewId) {
            String id = reviewId == null ? null : reviewToMessage.get(reviewId);
            return id == null ? Optional.empty() : find(id);
        }

        /** Messages by one author, newest first, optionally filtered by state (null = all). */
        public List<MessageRecord> forAuthor(String authorId, DeliveryState filter) {
            List<MessageRecord> out = new ArrayList<>();
            for (MessageRecord m : byId.values()) {
                if (m.getAuthorId().equals(authorId) && (filter == null || m.getState() == filter)) {
                    out.add(m);
                }
            }
            out.sort(Comparator.comparingLong(MessageRecord::getCreatedAt).reversed());
            return out;
        }

        /** Staff listing of all messages in a delivery state, newest first. */
        public List<MessageRecord> forState(DeliveryState filter) {
            List<MessageRecord> out = new ArrayList<>();
            for (MessageRecord m : byId.values()) {
                if (m.getState() == filter) out.add(m);
            }
            out.sort(Comparator.comparingLong(MessageRecord::getCreatedAt).reversed());
            return out;
        }

        public int size() {
            return byId.size();
        }
    }

    // ============================================================================================
    // 6 of 9: ImageUploadService
    // accepts only real PNG/JPG files up to 5 MB, owned by the uploader
    // ============================================================================================
    /**
     * Validated image upload API (SRS F2, U2 step 2, 4.2 "Input validation").
     *
     * <ul>
     *   <li>Only PNG and JPG are accepted. The file content (magic bytes) is checked, not the
     *       extension or the browser-supplied MIME type.</li>
     *   <li>Maximum size 5 MB; empty files are rejected.</li>
     *   <li>Image dimensions are read from the header without decoding the whole image and are
     *       capped at 8000 x 8000 to stop decompression bombs; corrupt headers are rejected.</li>
     *   <li>Files are saved under a random name with the extension of the detected type.</li>
     *   <li>Each upload is registered to its uploader; a message can only attach an image that the
     *       same user uploaded through this API (no external or forged URLs).</li>
     *   <li>A pending upload can be cancelled before sending (U2 A1), which deletes the file.</li>
     * </ul>
     *
     * Owner: Engineering Team (U2 upload API). The image payload contract towards the
     * Python service is Sudeeksha's.
     */
    public static class ImageUploadService {

        public static final long MAX_BYTES = 5L * 1024 * 1024;
        public static final int MAX_DIMENSION = 8000;

        private static final byte[] PNG_MAGIC = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        private static final byte[] JPEG_MAGIC = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};

        /** A validated upload that has not been attached to a message yet (or has). */
        private static final class Upload {
            final ContentAttachment attachment;
            final String ownerId;
            final Path file;
            volatile boolean used;

            Upload(ContentAttachment attachment, String ownerId, Path file) {
                this.attachment = attachment;
                this.ownerId = ownerId;
                this.file = file;
            }
        }

        private final Path uploadDir;
        private final AuditTrail audit;
        private final Map<String, Upload> uploads = new ConcurrentHashMap<>();

        public ImageUploadService(Path uploadDir, AuditTrail audit) {
            this.uploadDir = uploadDir;
            this.audit = audit;
        }

        /** Detects PNG/JPEG from the first bytes. Returns the MIME type or null. */
        public static String detectImageType(byte[] data) {
            if (data == null) return null;
            if (startsWith(data, PNG_MAGIC)) return "image/png";
            if (startsWith(data, JPEG_MAGIC)) return "image/jpeg";
            return null;
        }

        private static boolean startsWith(byte[] data, byte[] prefix) {
            if (data.length < prefix.length) return false;
            for (int i = 0; i < prefix.length; i++) if (data[i] != prefix[i]) return false;
            return true;
        }

        /**
         * Validates and stores an image.
         *
         * @return the attachment metadata the client sends back with the message
         * @throws ChatException 400 / 413 / 415 with a clear validation message (U2 E1)
         */
        public ContentAttachment store(byte[] data, String originalName, String ownerId) throws IOException {
            if (data == null || data.length == 0) {
                throw ChatException.badRequest("EMPTY_FILE", "The selected file is empty.");
            }
            if (data.length > MAX_BYTES) {
                throw new ChatException(413, "FILE_TOO_LARGE", "Images must be 5 MB or smaller.");
            }
            String mime = detectImageType(data);
            if (mime == null) {
                throw new ChatException(415, "UNSUPPORTED_FORMAT", "Only PNG and JPG images are accepted.");
            }
            checkDimensions(data);

            Files.createDirectories(uploadDir);
            String ext = "image/png".equals(mime) ? ".png" : ".jpg";
            String storedName = "img_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + ext;
            Path target = uploadDir.resolve(storedName).normalize();
            if (!target.startsWith(uploadDir.normalize())) {
                throw new ChatException(400, "BAD_PATH", "Invalid upload path.");
            }
            Files.write(target, data);

            String safeName = sanitiseName(originalName, ext);
            String uploadUrl = "/uploads/" + storedName;
            String cdnUrl = SupabaseGateway.getInstance().uploadImage(data, storedName, mime);
            if (cdnUrl != null && !cdnUrl.isBlank()) {
                uploadUrl = cdnUrl;
            }
            ContentAttachment att = new ContentAttachment(
                    "att-" + UUID.randomUUID().toString().substring(0, 8), safeName, uploadUrl, mime, data.length);
            uploads.put(att.getId(), new Upload(att, ownerId, target));
            audit.record(ownerId, "IMAGE_UPLOADED", att.getId(), mime + " " + data.length + " bytes");
            return att;
        }

        private static void checkDimensions(byte[] data) {
            try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
                Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
                if (!readers.hasNext()) {
                    throw new ChatException(415, "UNREADABLE_IMAGE", "The image could not be read. It may be corrupted.");
                }
                ImageReader reader = readers.next();
                try {
                    reader.setInput(in, true, true);
                    int w = reader.getWidth(0);
                    int h = reader.getHeight(0);
                    if (w <= 0 || h <= 0 || w > MAX_DIMENSION || h > MAX_DIMENSION) {
                        throw ChatException.badRequest("BAD_DIMENSIONS",
                                "Images must be between 1 and " + MAX_DIMENSION + " pixels on each side.");
                    }
                } finally {
                    reader.dispose();
                }
            } catch (IOException e) {
                throw new ChatException(415, "UNREADABLE_IMAGE", "The image could not be read. It may be corrupted.");
            }
        }

        private static String sanitiseName(String name, String ext) {
            if (name == null || name.isBlank()) return "image" + ext;
            String base = name.replaceAll("[\\\\/]", "_").replaceAll("[^A-Za-z0-9._ -]", "");
            if (base.length() > 80) base = base.substring(base.length() - 80);
            return base.isBlank() ? "image" + ext : base;
        }

        /**
         * Resolves the attachment a client sent with a message. The id must belong to an upload made
         * by the same user, so forged URLs are ignored.
         */
        public ContentAttachment resolveForSend(String attachmentId, String ownerId) {
            if (attachmentId == null || attachmentId.isBlank()) return null;
            Upload u = uploads.get(attachmentId);
            if (u == null || !u.ownerId.equals(ownerId)) {
                throw ChatException.badRequest("UNKNOWN_ATTACHMENT", "The image upload was not found. Please attach it again.");
            }
            u.used = true;
            return u.attachment;
        }

        /** Alternative flow A1: the user removes the image before sending. */
        public boolean cancel(String attachmentId, String ownerId) {
            Upload u = uploads.get(attachmentId);
            if (u == null || !u.ownerId.equals(ownerId) || u.used) return false;
            uploads.remove(attachmentId);
            try {
                Files.deleteIfExists(u.file);
            } catch (IOException e) {
                System.err.println("[ImageUploadService] Could not delete cancelled upload: " + e.getMessage());
            }
            audit.record(ownerId, "IMAGE_UPLOAD_CANCELLED", attachmentId, "");
            return true;
        }
    }

    // ============================================================================================
    // 7 of 9: MuteAndRateLimitService
    // stops muted users and users sending too fast; shows mute/probation notices
    // ============================================================================================
    /**
     * Enforces mutes, probation and the per-user rate limit on the messaging side
     * (SRS U2 E2: "A 15-minute mute or rate limit prevents sending"; U5: mute/probation notices;
     * U6: a trust penalty can be appealed).
     *
     * Deciding WHEN to penalise (trust-score policy) belongs to Prudveeswar / Ishan (F22, U12);
     * they call {@link #mute}, {@link #setProbation} and {@link #pardon}. This class makes sure the
     * decision is actually enforced when the user tries to send, and shown to the user.
     *
     * Owner: Engineering Team.
     */
    public static class MuteAndRateLimitService {

        public static final int DEFAULT_MUTE_MINUTES = 15;

        /** Current restriction of one user. */
        public static final class Restriction {
            private long mutedUntil;
            private String muteReason;
            private String mutedBy;
            private boolean probation;
            private String probationReason;
            private String penaltyId;

            public synchronized boolean isMuted(long now) { return mutedUntil > now; }
            public synchronized long getMutedUntil() { return mutedUntil; }
            public synchronized boolean isOnProbation() { return probation; }
            public synchronized String getPenaltyId() { return penaltyId; }
            public synchronized String getMutedBy() { return mutedBy; }
            public synchronized String getMuteReason() { return muteReason; }
            public synchronized String getProbationReason() { return probationReason; }
        }

        private final Map<String, Restriction> restrictions = new ConcurrentHashMap<>();
        private final Map<String, Deque<Long>> sendTimes = new ConcurrentHashMap<>();
        private final AuditTrail audit;
        private final NotificationService notifications;
        private final LongSupplier clock;
        private final int rateLimitCount;
        private final long rateLimitWindowMs;

        public MuteAndRateLimitService(AuditTrail audit, NotificationService notifications) {
            this(audit, notifications, System::currentTimeMillis, 5, 10_000);
        }

        /**
         * @param rateLimitCount    max messages allowed inside the window (default 5)
         * @param rateLimitWindowMs window length in ms (default 10 s)
         */
        public MuteAndRateLimitService(AuditTrail audit, NotificationService notifications, LongSupplier clock,
                                      int rateLimitCount, long rateLimitWindowMs) {
            this.audit = audit;
            this.notifications = notifications;
            this.clock = clock;
            this.rateLimitCount = rateLimitCount;
            this.rateLimitWindowMs = rateLimitWindowMs;
        }

        private Restriction of(String userId) {
            return restrictions.computeIfAbsent(userId, k -> new Restriction());
        }

        public Optional<Restriction> find(String userId) {
            return Optional.ofNullable(restrictions.get(userId));
        }

        /**
         * Called before every send. Throws 429 when the user is muted or is sending too fast.
         * A successful check counts towards the rate-limit window.
         */
        public void checkCanSend(String userId) {
            long now = clock.getAsLong();
            Restriction r = restrictions.get(userId);
            if (r != null && r.isMuted(now)) {
                long mins = Math.max(1, (r.getMutedUntil() - now + 59_999) / 60_000);
                throw new ChatException(429, "MUTED",
                        "You are muted for another " + mins + " minute(s) and cannot send messages."
                                + " Open My Messages to see the reason or appeal.");
            }
            Deque<Long> times = sendTimes.computeIfAbsent(userId, k -> new ArrayDeque<>());
            synchronized (times) {
                while (!times.isEmpty() && now - times.peekFirst() > rateLimitWindowMs) times.pollFirst();
                if (times.size() >= rateLimitCount) {
                    long wait = Math.max(1, (rateLimitWindowMs - (now - times.peekFirst()) + 999) / 1000);
                    throw new ChatException(429, "RATE_LIMITED",
                            "You are sending messages too quickly. Please wait " + wait + " second(s).");
                }
                times.addLast(now);
            }
        }

        public String mute(String userId, int minutes, String actor, String reason) {
            if (minutes <= 0) minutes = DEFAULT_MUTE_MINUTES;
            if (minutes > 24 * 60) throw ChatException.badRequest("INVALID_DURATION", "A mute can last at most 24 hours.");
            Restriction r = of(userId);
            String penaltyId;
            synchronized (r) {
                r.mutedUntil = clock.getAsLong() + minutes * 60_000L;
                r.muteReason = reason;
                r.mutedBy = actor;
                r.penaltyId = "pen-" + UUID.randomUUID().toString().substring(0, 8);
                penaltyId = r.penaltyId;
            }
            audit.record(actor, "USER_MUTED", userId, minutes + " min: " + reason);
            notifications.notify(userId, "MUTE",
                    "You have been muted for " + minutes + " minutes. Reason: " + reason + ". You can appeal once.", penaltyId);
            return penaltyId;
        }

        public String setProbation(String userId, boolean on, String actor, String reason) {
            Restriction r = of(userId);
            String penaltyId;
            synchronized (r) {
                r.probation = on;
                r.probationReason = on ? reason : null;
                if (on) r.penaltyId = "pen-" + UUID.randomUUID().toString().substring(0, 8);
                penaltyId = r.penaltyId;
            }
            audit.record(actor, on ? "USER_PROBATION" : "USER_PROBATION_ENDED", userId, reason);
            notifications.notify(userId, "PROBATION",
                    on ? "Your account is on probation. Reason: " + reason + ". Further violations may lead to a mute."
                       : "Your probation has ended.", penaltyId);
            return penaltyId;
        }

        /** Lifts a mute and probation (Moderator pardon, or an overturned penalty appeal). */
        public void pardon(String userId, String actor, String reason) {
            Restriction r = restrictions.get(userId);
            if (r == null) return;
            synchronized (r) {
                r.mutedUntil = 0;
                r.probation = false;
                r.probationReason = null;
            }
            audit.record(actor, "USER_PARDONED", userId, reason);
            notifications.notify(userId, "PARDON", "Your restriction was lifted by a moderator. Reason: " + reason, null);
        }

        /** True when {@code penaltyId} is the user's current, still active penalty. */
        public boolean isActivePenalty(String userId, String penaltyId) {
            Restriction r = restrictions.get(userId);
            if (r == null || penaltyId == null) return false;
            long now = clock.getAsLong();
            return penaltyId.equals(r.getPenaltyId()) && (r.isMuted(now) || r.isOnProbation());
        }

        /** Notice block shown in the messaging portal (U5 step 4). */
        public String noticesJson(String userId) {
            Restriction r = restrictions.get(userId);
            long now = clock.getAsLong();
            Json.Obj o = Json.obj();
            if (r != null && r.isMuted(now)) {
                o.put("mute", Json.obj()
                        .put("until", Instant.ofEpochMilli(r.getMutedUntil()).toString())
                        .put("secondsLeft", (r.getMutedUntil() - now) / 1000)
                        .put("reason", r.getMuteReason())
                        .put("penaltyId", r.getPenaltyId()));
            } else {
                o.put("mute", null);
            }
            if (r != null && r.isOnProbation()) {
                o.put("probation", Json.obj().put("reason", r.getProbationReason()).put("penaltyId", r.getPenaltyId()));
            } else {
                o.put("probation", null);
            }
            return o.toJson();
        }
    }

    // ============================================================================================
    // 8 of 9: NotificationService
    // private inbox per user ("your message was removed", "appeal accepted"...)
    // ============================================================================================
    /**
     * Per-user notification inbox (SRS U4/U11: "Chat-side ... notifications").
     *
     * The SSE broadcaster sends the same event to every connected browser, so notifications are
     * NOT pushed with their text. Instead a tiny {@code notifications_changed} event carrying only
     * the target user id is broadcast, and that user's browser fetches its own inbox through the
     * authenticated API. Nobody else can read the text.
     *
     * Owner: Engineering Team.
     */
    public static class NotificationService {

        private static final int MAX_PER_USER = 100;

        /** One notification shown in the user's inbox. */
        public static final class Notification implements Json.Jsonable {
            private final String id;
            private final long at;
            private final String kind;
            private final String text;
            private final String refId;
            private volatile boolean read;

            Notification(String kind, String text, String refId) {
                this.id = "ntf-" + UUID.randomUUID().toString().substring(0, 8);
                this.at = System.currentTimeMillis();
                this.kind = kind;
                this.text = text;
                this.refId = refId;
            }

            public String getKind() { return kind; }
            public String getText() { return text; }
            public boolean isRead() { return read; }

            @Override
            public String toJson() {
                return Json.obj()
                        .put("id", id)
                        .put("at", Instant.ofEpochMilli(at).toString())
                        .put("kind", kind)
                        .put("text", text)
                        .put("refId", refId)
                        .put("read", read)
                        .toJson();
            }
        }

        private final EventBroadcaster broadcaster;
        private final Map<String, Deque<Notification>> inbox = new ConcurrentHashMap<>();

        /** @param broadcaster may be null in unit tests */
        public NotificationService(EventBroadcaster broadcaster) {
            this.broadcaster = broadcaster;
        }

        public void notify(String userId, String kind, String text, String refId) {
            if (userId == null) return;
            Deque<Notification> box = inbox.computeIfAbsent(userId, k -> new ConcurrentLinkedDeque<>());
            box.addFirst(new Notification(kind, text, refId));
            while (box.size() > MAX_PER_USER) box.pollLast();
            if (broadcaster != null) {
                broadcaster.broadcast("notifications_changed", Json.obj().put("userId", userId).toJson());
            }
        }

        public List<Notification> list(String userId) {
            Deque<Notification> box = inbox.get(userId);
            return box == null ? new ArrayList<>() : new ArrayList<>(box);
        }

        public int unreadCount(String userId) {
            int n = 0;
            for (Notification x : list(userId)) if (!x.read) n++;
            return n;
        }

        public void markAllRead(String userId) {
            for (Notification x : list(userId)) x.read = true;
        }
    }

    // ============================================================================================
    // 9 of 9: SendMessageService
    // the Send button: validate -> mute check -> moderation -> record -> reply
    // ============================================================================================
    /**
     * Chat-side sendMessages around the existing {@link MessageService} (Decorator-style wrapper).
     *
     * <p>U2 Send Message, Platform part: validates the request, checks mute / rate limit, submits the
     * content to the Java moderation gateway (MessageService -> IModerationService), stores the
     * outcome in the {@link MessageRecordStore}, and answers the chat UI with a delivery state and a
     * user-safe reason (no model scores).</p>
     *
     * <p>U2 E3: if the moderation call fails or returns nothing, the message is NOT delivered; it is
     * held in the review queue as Pending Review.</p>
     *
     * <p>U4: review-queue decisions are routed through here so double handling is refused (E2) and
     * the decision is mirrored into the sender's status list by the {@link StaffDecisionService}.</p>
     *
     * The existing MessageService is not modified; it is wrapped.
     *
     * Owner: Engineering Team.
     */
    public static class SendMessageService {

        public static final int MAX_TEXT_LENGTH = 2000;

        private final MessageService messageService;
        private final GuildManager guildManager;
        private final EventBroadcaster broadcaster;
        private final MessageRecordStore records;
        private final MuteAndRateLimitService restrictions;
        private final ImageUploadService uploads;
        private final StaffDecisionService staffDecisions;
        private final AuditTrail audit;

        public SendMessageService(MessageService messageService, GuildManager guildManager, EventBroadcaster broadcaster,
                                        MessageRecordStore records, MuteAndRateLimitService restrictions, ImageUploadService uploads,
                                        StaffDecisionService staffDecisions, AuditTrail audit) {
            this.messageService = messageService;
            this.guildManager = guildManager;
            this.broadcaster = broadcaster;
            this.records = records;
            this.restrictions = restrictions;
            this.uploads = uploads;
            this.staffDecisions = staffDecisions;
            this.audit = audit;
        }

        /** Builds the chat {@link User} for a signed-in account. The server, not the browser, decides who the author is. */
        public static User toChatUser(Account account, String avatarColorOverride) {
            String color = avatarColorOverride != null && avatarColorOverride.matches("#[0-9a-fA-F]{6}")
                    ? avatarColorOverride : account.getAvatarColor();
            String tag = String.format("%04d", Math.abs(account.getId().hashCode()) % 10000);
            String role = account.getRole() == Role.USER ? "Member" : account.getRole().getLabel();
            return new User(account.getId(), account.getDisplayName(), tag, color, null, "online", false, role);
        }

        /**
         * Sends a message for the signed-in account.
         *
         * @return JSON compatible with the existing chat client (success / reviewPending / alertMessage /
         *         message / verdict) plus {@code deliveryState}, {@code trackedId} and {@code reason}.
         */
        public String send(Account account, String channelId, String content, String attachmentId, String avatarColor) {
            // ---- 1. Validate input (U2 E1) -------------------------------------------------
            Channel channel = guildManager.getChannel(channelId == null || channelId.isBlank() ? "ch-general" : channelId);
            if (channel == null) throw ChatException.notFound("That conversation does not exist.");
            if (channel.getType() == ChannelType.AUDIT_LOGS) {
                throw ChatException.forbidden("#" + channel.getName() + " is a read-only audit channel.");
            }
            String text = content == null ? "" : content.strip();
            if (text.length() > MAX_TEXT_LENGTH) {
                throw ChatException.badRequest("TEXT_TOO_LONG", "Messages can be at most " + MAX_TEXT_LENGTH + " characters.");
            }
            ContentAttachment attachment = uploads.resolveForSend(attachmentId, account.getId());
            if (text.isEmpty() && attachment == null) {
                throw ChatException.badRequest("EMPTY_MESSAGE", "Type a message or attach a PNG/JPG image.");
            }

            // ---- 2. Mute / rate limit (U2 E2) ---------------------------------------------
            restrictions.checkCanSend(account.getId());

            User author = toChatUser(account, avatarColor);

            // ---- 3. Submit to the moderation gateway (U2 step 2-4) ------------------------
            MessagePostingResult result;
            try {
                result = messageService.postMessage(channel.getId(), author, text, attachment);
            } catch (RuntimeException e) {
                // U2 E3: a failed moderation call must never be treated as approval.
                return holdBecauseCheckFailed(account, author, channel, text, attachment, e);
            }
            if (result == null || (result.getVerdict() == null && result.getPostedMessage() == null)) {
                return holdBecauseCheckFailed(account, author, channel, text, attachment,
                        new IllegalStateException("empty moderation result"));
            }

            // ---- 4. Record the outcome and answer with a safe reason ----------------------
            ModerationVerdict verdict = result.getVerdict();
            String reason = FriendlyReasons.describe(verdict);
            MessageRecord messageRecord;
            String alert;

            if (!result.isSuccess()) {
                String id = "blk-" + UUID.randomUUID().toString().substring(0, 8);
                messageRecord = records.add(new MessageRecord(id, channel.getId(), channel.getName(), author, text, attachment,
                        System.currentTimeMillis(), DeliveryState.BLOCKED, "Blocked automatically: " + reason, "AutoMod"));
                alert = "Your message was not sent because " + reason + ". You can appeal from My Messages.";
                audit.record(account.getUsername(), "MESSAGE_BLOCKED", id, "channel=" + channel.getName());
            } else if (result.isReviewPending()) {
                Message pending = result.getPostedMessage();
                messageRecord = records.add(new MessageRecord(pending.getId(), channel.getId(), channel.getName(), author, text, attachment,
                        pending.getTimestamp(), DeliveryState.PENDING_REVIEW, "Held for review: " + reason, "AutoMod"));
                records.linkReview(messageRecord, result.getReviewId());
                alert = "Your message is held for a moderator because " + reason + ". Others cannot see it yet.";
                audit.record(account.getUsername(), "MESSAGE_HELD", messageRecord.getId(), "review=" + result.getReviewId());
            } else {
                Message delivered = result.getPostedMessage();
                messageRecord = records.add(new MessageRecord(delivered.getId(), channel.getId(), channel.getName(), author, text,
                        attachment, delivered.getTimestamp(), DeliveryState.DELIVERED, "Delivered", "AutoMod"));
                messageRecord.setVisibleSnapshot(delivered);
                alert = null;
            }

            // Retain internal evidence for staff review, including automatically blocked items.
            messageRecord.setModerationVerdict(verdict);

            // Supabase BFF Persistence (Zero-exposure backend sync)
            SupabaseGateway.getInstance().syncMessage(messageRecord);
            if (result.isReviewPending() && result.getReviewId() != null) {
                SupabaseGateway.getInstance().syncReview(result.getReviewId(), messageRecord, verdict);
            }

            return Json.obj()
                    .put("success", result.isSuccess())
                    .put("reviewPending", result.isReviewPending())
                    .put("reviewId", result.getReviewId())
                    .put("alertMessage", alert)
                    .put("deliveryState", messageRecord.getState().name())
                    .put("trackedId", messageRecord.getId())
                    .put("reason", reason)
                    .put("message", result.getPostedMessage() == null ? null : Json.raw(withoutVerdict(result.getPostedMessage()).toJson()))
                    .put("verdict", safeVerdict(verdict, reason))
                    .toJson();
        }

        /** Copy of a message without its internal verdict, so scores never reach the sender. */
        private static Message withoutVerdict(Message m) {
            return new Message(m.getId(), m.getChannelId(), m.getAuthor(), m.getContent(), m.getAttachment(),
                    m.getTimestamp(), null, m.getStatus(), m.isSystem());
        }

        /** Verdict object the chat client understands, without scores, thresholds or tier names. */
        private static Json.Obj safeVerdict(ModerationVerdict v, String reason) {
            if (v == null) {
                return Json.obj().put("status", "REVIEW").put("isAccept", false).put("isReview", true)
                        .put("isBlocked", false).put("violationDetails", reason);
            }
            return Json.obj()
                    .put("status", v.getStatus().name())
                    .put("displayName", v.getStatus().getDisplayName())
                    .put("isAccept", v.isAccept())
                    .put("isReview", v.isReview())
                    .put("isBlocked", v.isBlocked())
                    .put("violationDetails", v.isAccept() ? "" : "This message " + reason.replaceFirst("^it ", "") + ".");
        }

        private String holdBecauseCheckFailed(Account account, User author, Channel channel, String text,
                                              ContentAttachment attachment, Exception cause) {
            String id = "msg-" + UUID.randomUUID().toString().substring(0, 8);
            Message pending = new Message(id, channel.getId(), author, text, attachment, System.currentTimeMillis(),
                    null, MessageStatus.PENDING_REVIEW, false);
            ReviewItem item = messageService.getQueueService().enqueue(pending, null, channel.getName());
            if (broadcaster != null) broadcaster.broadcast("review_queued", item.toJson());

            MessageRecord messageRecord = records.add(new MessageRecord(id, channel.getId(), channel.getName(), author, text, attachment,
                    pending.getTimestamp(), DeliveryState.PENDING_REVIEW, "Held for review: " + FriendlyReasons.CHECK_UNAVAILABLE, "system"));
            records.linkReview(messageRecord, item.getId());
            audit.record(account.getUsername(), "MODERATION_FAILED_HELD", id, String.valueOf(cause.getMessage()));

            return Json.obj()
                    .put("success", true)
                    .put("reviewPending", true)
                    .put("reviewId", item.getId())
                    .put("alertMessage", "Your message is held for a moderator because " + FriendlyReasons.CHECK_UNAVAILABLE + ".")
                    .put("deliveryState", DeliveryState.PENDING_REVIEW.name())
                    .put("trackedId", id)
                    .put("reason", FriendlyReasons.CHECK_UNAVAILABLE)
                    .put("message", Json.raw(pending.toJson()))
                    .put("verdict", safeVerdict(null, FriendlyReasons.CHECK_UNAVAILABLE))
                    .toJson();
        }

        /**
         * Applies a review-queue decision (Approve / Reject) and mirrors it to the sender.
         * Refuses items that another moderator already handled (U4 E2).
         */
        public synchronized ReviewItem resolveReview(String reviewId, boolean approve, String moderator, String note) {
            ReviewItem existing = messageService.getQueueService().getById(reviewId);
            if (existing == null) throw ChatException.notFound("Review item not found: " + reviewId);
            if (!existing.isPending()) {
                throw ChatException.conflict("ALREADY_HANDLED",
                        "This item was already " + existing.getStatus().toLowerCase() + " by " + existing.getReviewedBy() + ". Refresh the queue.");
            }
            ReviewItem item = approve
                    ? messageService.approveMessage(reviewId, moderator, note)
                    : messageService.rejectMessage(reviewId, moderator, note);
            staffDecisions.onReviewResolved(item, moderator);
            return item;
        }

        /** Hook used when a review was resolved through the legacy (unauthenticated) path. */
        public void afterLegacyReview(ReviewItem item, String moderator) {
            staffDecisions.onReviewResolved(item, moderator);
        }
    }
}
