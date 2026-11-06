package com.conmod.chat.service;

import com.conmod.chat.auth.UserAccounts.Account;
import com.conmod.chat.messaging.ChatMessages.MessageRecord;
import com.conmod.chat.model.ContentAttachment;
import com.conmod.chat.model.ModerationCategory;
import com.conmod.chat.model.ModerationVerdict;
import com.conmod.chat.util.WebHelpers.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * Backend-For-Frontend (BFF) Gateway for Supabase integration.
 * Securely communicates with Supabase Postgres REST API and Supabase Storage
 * on the backend so NO API keys or secrets are EVER exposed to the frontend browser or bundles.
 *
 * Credentials are read exclusively from environment variables (SUPABASE_URL, SUPABASE_ANON_KEY /
 * SUPABASE_SERVICE_ROLE_KEY) or local .env file.
 */
public final class SupabaseGateway {

    private static final SupabaseGateway INSTANCE = new SupabaseGateway();

    public static SupabaseGateway getInstance() {
        return INSTANCE;
    }

    private final String url;
    private final String apiKey;
    private final HttpClient httpClient;
    private final boolean configured;

    private SupabaseGateway() {
        String resolvedUrl = System.getenv("SUPABASE_URL");
        String resolvedKey = System.getenv("SUPABASE_ANON_KEY");
        if (resolvedKey == null || resolvedKey.isBlank()) {
            resolvedKey = System.getenv("SUPABASE_SERVICE_ROLE_KEY");
        }

        // Fallback to local .env file if not present in system environment variables
        if ((resolvedUrl == null || resolvedUrl.isBlank()) || (resolvedKey == null || resolvedKey.isBlank())) {
            Path[] candidatePaths = {
                    Paths.get(".env"),
                    Paths.get("..", ".env"),
                    Paths.get(System.getProperty("user.dir", "."), ".env")
            };
            for (Path p : candidatePaths) {
                if (Files.exists(p) && Files.isReadable(p)) {
                    try (BufferedReader reader = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            line = line.trim();
                            if (line.isEmpty() || line.startsWith("#")) continue;
                            int eq = line.indexOf('=');
                            if (eq > 0) {
                                String k = line.substring(0, eq).trim();
                                String v = line.substring(eq + 1).trim();
                                if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) {
                                    v = v.substring(1, v.length() - 1);
                                }
                                if ("SUPABASE_URL".equalsIgnoreCase(k) && (resolvedUrl == null || resolvedUrl.isBlank())) {
                                    resolvedUrl = v;
                                } else if (("SUPABASE_ANON_KEY".equalsIgnoreCase(k) || "SUPABASE_SERVICE_ROLE_KEY".equalsIgnoreCase(k))
                                        && (resolvedKey == null || resolvedKey.isBlank())) {
                                    resolvedKey = v;
                                }
                            }
                        }
                    } catch (IOException ignored) {}
                }
            }
        }

        if (resolvedUrl != null) resolvedUrl = resolvedUrl.replaceAll("/+$", "");

        this.url = resolvedUrl;
        this.apiKey = resolvedKey;
        this.configured = (this.url != null && !this.url.isBlank() && this.apiKey != null && !this.apiKey.isBlank());

        if (this.configured) {
            this.httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();
            System.out.println("[SupabaseGateway] Secure BFF persistence initialized for: " + this.url);
        } else {
            this.httpClient = null;
            System.out.println("[SupabaseGateway] Supabase credentials not configured; local storage mode active.");
        }
    }

    public boolean isConfigured() {
        return configured;
    }

    public String getUrl() {
        return url;
    }

    /**
     * Asynchronously sync user profile to Supabase Postgres (profiles table).
     */
    public void syncProfile(Account account) {
        if (!configured || account == null) return;
        CompletableFuture.runAsync(() -> {
            try {
                String payload = Json.obj()
                        .put("id", account.getId())
                        .put("username", account.getUsername())
                        .put("display_name", account.getDisplayName())
                        .put("role", account.getRole().name())
                        .put("avatar_color", account.getAvatarColor())
                        .toJson();

                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url + "/rest/v1/profiles?on_conflict=id"))
                        .header("Content-Type", "application/json")
                        .header("apikey", apiKey)
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Prefer", "resolution=merge-duplicates")
                        .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                        .timeout(Duration.ofSeconds(5))
                        .build();

                HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 400) {
                    System.err.println("[SupabaseGateway] Profile sync status " + res.statusCode() + ": " + res.body());
                }
            } catch (Exception e) {
                System.err.println("[SupabaseGateway] Note: Profile sync async: " + e.getMessage());
            }
        });
    }

    /**
     * Asynchronously sync message to Supabase Postgres (messages table).
     */
    public void syncMessage(MessageRecord record) {
        if (!configured || record == null) return;
        CompletableFuture.runAsync(() -> {
            try {
                ContentAttachment att = record.getAttachment();
                var author = record.getAuthor();
                String authorName = author != null ? author.getUsername() : "User";
                String authorId = author != null ? author.getId() : "anon";
                String authorRole = author != null ? author.getRole() : "USER";
                String avatarColor = author != null ? author.getAvatarColor() : "#5865F2";
                String contentText = record.getContent() != null ? record.getContent() : "";

                String payload = Json.obj()
                        .put("id", record.getId())
                        .put("channel_id", record.getChannelId() != null ? record.getChannelId() : "ch-general")
                        .put("author_id", authorId)
                        .put("author_name", authorName)
                        .put("author_role", authorRole)
                        .put("avatar_color", avatarColor)
                        .put("text", contentText)
                        .put("attachment_filename", att != null ? att.getFileName() : null)
                        .put("attachment_url", att != null ? att.getUrl() : null)
                        .put("attachment_type", att != null ? att.getContentType() : null)
                        .put("attachment_size", att != null ? att.getSizeBytes() : null)
                        .put("delivery_state", record.getState() != null ? record.getState().name() : "DELIVERED")
                        .toJson();

                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url + "/rest/v1/messages?on_conflict=id"))
                        .header("Content-Type", "application/json")
                        .header("apikey", apiKey)
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Prefer", "resolution=merge-duplicates")
                        .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                        .timeout(Duration.ofSeconds(5))
                        .build();

                HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 400) {
                    System.err.println("[SupabaseGateway] Message sync status " + res.statusCode() + ": " + res.body());
                }
            } catch (Exception e) {
                System.err.println("[SupabaseGateway] Note: Message sync async: " + e.getMessage());
            }
        });
    }

    /**
     * Asynchronously sync review incident to Supabase Postgres (moderation_reviews table).
     */
    public void syncReview(String reviewId, MessageRecord record, ModerationVerdict verdict) {
        if (!configured || reviewId == null || record == null) return;
        CompletableFuture.runAsync(() -> {
            try {
                var scores = verdict != null ? verdict.getScores() : null;
                var author = record.getAuthor();
                String authorName = author != null ? author.getUsername() : "User";
                String contentText = record.getContent() != null ? record.getContent() : "";

                String payload = Json.obj()
                        .put("id", reviewId)
                        .put("message_id", record.getId())
                        .put("author_name", authorName)
                        .put("content_text", contentText)
                        .put("status", "PENDING")
                        .put("verdict", verdict != null && verdict.getStatus() != null ? verdict.getStatus().name() : "REVIEW")
                        .put("toxic_score", scores != null ? scores.get(ModerationCategory.TOXIC) : null)
                        .put("threat_score", scores != null ? scores.get(ModerationCategory.THREAT) : null)
                        .put("insult_score", scores != null ? scores.get(ModerationCategory.INSULT) : null)
                        .put("hate_score", scores != null ? scores.get(ModerationCategory.IDENTITY_HATE) : null)
                        .put("reasons", verdict != null && verdict.getReasons() != null ? String.join(", ", verdict.getReasons()) : "Held for moderation")
                        .toJson();

                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url + "/rest/v1/moderation_reviews?on_conflict=id"))
                        .header("Content-Type", "application/json")
                        .header("apikey", apiKey)
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Prefer", "resolution=merge-duplicates")
                        .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                        .timeout(Duration.ofSeconds(5))
                        .build();

                HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 400) {
                    System.err.println("[SupabaseGateway] Review sync status " + res.statusCode() + ": " + res.body());
                }
            } catch (Exception e) {
                System.err.println("[SupabaseGateway] Note: Review sync async: " + e.getMessage());
            }
        });
    }

    /**
     * Upload an image to Supabase Storage bucket ('chat-images') server-side.
     * Returns the public CDN URL on success, or null on failure.
     */
    public String uploadImage(byte[] data, String storedName, String mimeType) {
        if (!configured || data == null || data.length == 0) return null;
        try {
            String path = "attachments/" + storedName;
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url + "/storage/v1/object/chat-images/" + path))
                    .header("Content-Type", mimeType != null ? mimeType : "image/png")
                    .header("apikey", apiKey)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("x-upsert", "true")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(data))
                    .timeout(Duration.ofSeconds(8))
                    .build();

            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 200 || res.statusCode() == 201) {
                return url + "/storage/v1/object/public/chat-images/" + path;
            } else {
                System.err.println("[SupabaseGateway] Storage upload status " + res.statusCode() + ": " + res.body());
            }
        } catch (Exception e) {
            System.err.println("[SupabaseGateway] Note: Storage upload async: " + e.getMessage());
        }
        return null;
    }
}
