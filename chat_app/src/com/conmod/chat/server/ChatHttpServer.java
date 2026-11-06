package com.conmod.chat.server;

import com.conmod.chat.auth.LoginSystem.AuthFilter;
import com.conmod.chat.messaging.ChatPlatform;
import com.conmod.chat.model.*;
import com.conmod.chat.service.EventBroadcaster;
import com.conmod.chat.service.GuildManager;
import com.conmod.chat.service.MessagePostingResult;
import com.conmod.chat.service.MessageService;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.conmod.chat.moderation.CompositeModerationService;

/**
 * Built-in lightweight HTTP server for the Chat Messaging Platform.
 * Uses Java Standard Edition's com.sun.net.httpserver.HttpServer with zero external JAR dependencies.
 * Provides complete REST and SSE endpoints for Chat application clients and JavaFX Desktop moderator applications.
 */
public class ChatHttpServer {
    private final int port;
    private final GuildManager guildManager;
    private final MessageService messageService;
    private final EventBroadcaster eventBroadcaster;
    private final Path webRootDir;
    private final Path uploadDir;
    private HttpServer server;

    // [ChatApp] Chat features: sign-in, delivery states, reports, appeals, staff decisions (null = old behaviour).
    private ChatPlatform platform;

    public ChatHttpServer(int port, 
                             GuildManager guildManager, 
                             MessageService messageService, 
                             EventBroadcaster eventBroadcaster, 
                             Path webRootDir, 
                             Path uploadDir) {
        this.port = port;
        this.guildManager = guildManager;
        this.messageService = messageService;
        this.eventBroadcaster = eventBroadcaster;
        this.webRootDir = webRootDir;
        this.uploadDir = uploadDir;
    }

    /** [ChatApp] Plugs in the Chat features (sign-in, statuses, reports, appeals). Call before {@link #start()}. */
    public void setChatPlatform(ChatPlatform platform) {
        this.platform = platform;
    }

    /** [ChatApp] Adds the role-based access filter to a context when the Chat features are plugged in. */
    private void secure(HttpContext ctx, AuthFilter.Access access) {
        if (platform != null) {
            ctx.getFilters().add(platform.filter(access));
        }
    }

    /** [ChatApp] True when the request carries a valid session (set by AuthFilter). */
    private boolean signedIn(HttpExchange exchange) {
        return platform != null && AuthFilter.session(exchange).isPresent();
    }

    public void start() throws IOException {
        Files.createDirectories(uploadDir);
        server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor() != null 
                ? Executors.newVirtualThreadPerTaskExecutor() 
                : Executors.newFixedThreadPool(16));

        // Static & Core Web Handlers
        // [ChatApp] Each context now gets an access rule: chat routes need a session,
        // moderation routes need a Moderator/Admin session (SRS F17). Pages are guarded too.
        HttpContext root = server.createContext("/", new StaticWebHandler());
        if (platform != null) root.getFilters().add(platform.pageFilter());
        secure(server.createContext("/uploads", new UploadFileHandler()), AuthFilter.Access.SIGNED_IN);
        secure(server.createContext("/api/guild", new GuildHandler()), AuthFilter.Access.SIGNED_IN);
        secure(server.createContext("/api/channels/messages", new MessageHandler()), AuthFilter.Access.SIGNED_IN);
        secure(server.createContext("/api/upload", new ImageUploadHandler()), AuthFilter.Access.SIGNED_IN);
        secure(server.createContext("/api/events", new EventsHandler()), AuthFilter.Access.SIGNED_IN);
        secure(server.createContext("/api/thresholds", new ThresholdsHandler()), AuthFilter.Access.SIGNED_IN);
        secure(server.createContext("/api/moderation/context", new ContextHandler()), AuthFilter.Access.SIGNED_IN);
        secure(server.createContext("/api/context", new ContextHandler()), AuthFilter.Access.SIGNED_IN);
        secure(server.createContext("/api/stats", new StatsHandler()), AuthFilter.Access.STAFF);

        // Dedicated Moderation & JavaFX Desktop Application Handlers
        secure(server.createContext("/api/moderation/queue", new ModerationQueueHandler()), AuthFilter.Access.STAFF);
        secure(server.createContext("/api/moderation/review", new ModerationReviewHandler()), AuthFilter.Access.STAFF);
        secure(server.createContext("/api/moderation/stats", new StatsHandler()), AuthFilter.Access.STAFF);

        // [ChatApp] New endpoints: /api/auth/*, /api/chat/*, /api/staff/*
        if (platform != null) {
            platform.registerRoutes(server);
        }

        server.start();
        System.out.println("================================================================================");
        System.out.println(" ConMod Chat Messaging Platform started on http://localhost:" + port);
        System.out.println(" Web UI:            http://localhost:" + port + "/");
        System.out.println(" Moderation Queue:  http://localhost:" + port + "/api/moderation/queue");
        System.out.println(" Real-Time Events:  http://localhost:" + port + "/api/events");
        System.out.println("================================================================================");
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    // --- Helper Methods ---

    private static void sendJsonResponse(HttpExchange exchange, int statusCode, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, Authorization");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void handleCorsPreflight(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, Authorization");
        exchange.sendResponseHeaders(204, -1);
    }

    private static String readRequestBody(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody();
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int read;
            while ((read = is.read(buf)) != -1) {
                baos.write(buf, 0, read);
            }
            return baos.toString(StandardCharsets.UTF_8);
        }
    }

    private static Map<String, String> parseQueryParams(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) return map;
        for (String param : query.split("&")) {
            String[] pair = param.split("=", 2);
            String key = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
            String value = pair.length > 1 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
            map.put(key, value);
        }
        return map;
    }

    // --- Handler Classes ---

    private class StaticWebHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                handleCorsPreflight(exchange);
                return;
            }

            String pathStr = exchange.getRequestURI().getPath();
            if (pathStr.equals("/") || pathStr.isEmpty()) {
                pathStr = "/index.html";
            }

            Path requestedFile = webRootDir.resolve(pathStr.startsWith("/") ? pathStr.substring(1) : pathStr).normalize();
            if (!requestedFile.startsWith(webRootDir) || !Files.exists(requestedFile) || Files.isDirectory(requestedFile)) {
                // Try fallback to index.html for SPA routes
                requestedFile = webRootDir.resolve("index.html");
                if (!Files.exists(requestedFile)) {
                    String notFound = "<h1>404 Not Found</h1>";
                    exchange.sendResponseHeaders(404, notFound.length());
                    try (OutputStream os = exchange.getResponseBody()) { os.write(notFound.getBytes()); }
                    return;
                }
            }

            String contentType = getMimeType(requestedFile.getFileName().toString());
            byte[] fileBytes = Files.readAllBytes(requestedFile);
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.sendResponseHeaders(200, fileBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(fileBytes);
            }
        }

        private String getMimeType(String filename) {
            if (filename.endsWith(".html")) return "text/html; charset=UTF-8";
            if (filename.endsWith(".css")) return "text/css; charset=UTF-8";
            if (filename.endsWith(".js")) return "application/javascript; charset=UTF-8";
            if (filename.endsWith(".svg")) return "image/svg+xml";
            if (filename.endsWith(".png")) return "image/png";
            if (filename.endsWith(".jpg") || filename.endsWith(".jpeg")) return "image/jpeg";
            if (filename.endsWith(".gif")) return "image/gif";
            if (filename.endsWith(".webp")) return "image/webp";
            return "application/octet-stream";
        }
    }

    private class UploadFileHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String pathStr = exchange.getRequestURI().getPath();
            String relative = pathStr.replace("/uploads", "");
            if (relative.startsWith("/")) relative = relative.substring(1);

            Path file = uploadDir.resolve(relative).normalize();
            if (!file.startsWith(uploadDir) || !Files.exists(file) || Files.isDirectory(file)) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }

            String contentType = Files.probeContentType(file);
            if (contentType == null) contentType = "image/jpeg";

            byte[] bytes = Files.readAllBytes(file);
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.getResponseHeaders().set("Cache-Control", "max-age=86400");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private class GuildHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                handleCorsPreflight(exchange);
                return;
            }
            sendJsonResponse(exchange, 200, guildManager.getGuild().toJson());
        }
    }

    private class MessageHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                handleCorsPreflight(exchange);
                return;
            }

            String method = exchange.getRequestMethod();
            if ("GET".equalsIgnoreCase(method)) {
                // Fetch recent messages for a channel
                Map<String, String> query = parseQueryParams(exchange.getRequestURI().getQuery());
                String channelId = query.getOrDefault("channelId", "ch-general");
                Channel channel = guildManager.getChannel(channelId);
                if (channel == null) {
                    sendJsonResponse(exchange, 404, "{\"error\":\"Channel not found\"}");
                    return;
                }

                List<Message> msgs = channel.getRecentMessages(100);
                StringBuilder sb = new StringBuilder("{\"channelId\":\"").append(channelId).append("\",\"messages\":[");
                for (int i = 0; i < msgs.size(); i++) {
                    if (i > 0) sb.append(",");
                    sb.append(msgs.get(i).toJson());
                }
                sb.append("]}");
                sendJsonResponse(exchange, 200, sb.toString());
            } else if ("POST".equalsIgnoreCase(method)) {
                // [ChatApp] Signed-in users go through SendMessageService: server-side author,
                // validation, mute/rate limit, delivery state tracking and safe reasons.
                if (signedIn(exchange)) {
                    platform.sendHandler().handle(exchange);
                    return;
                }
                // Legacy path (only reachable with -Dconmod.auth=off)
                // Post a new message with live content moderation check
                String body = readRequestBody(exchange);
                handleNewMessagePost(exchange, body);
            } else {
                exchange.sendResponseHeaders(405, -1);
            }
        }

        private void handleNewMessagePost(HttpExchange exchange, String body) throws IOException {
            String channelId = extractJsonString(body, "channelId");
            if (channelId == null || channelId.isEmpty()) channelId = "ch-general";

            String content = extractJsonString(body, "content");
            String username = extractJsonString(body, "username");
            if (username == null || username.trim().isEmpty()) username = "ChatUser";
            String avatarColor = extractJsonString(body, "avatarColor");
            if (avatarColor == null || avatarColor.isEmpty()) avatarColor = "#5865F2";

            // Parse optional attachment
            ContentAttachment attachment = null;
            if (body.contains("\"attachment\"") && !body.contains("\"attachment\":null")) {
                String attId = extractJsonString(body, "id");
                String attName = extractJsonString(body, "fileName");
                String attUrl = extractJsonString(body, "url");
                String attType = extractJsonString(body, "contentType");
                if (attUrl != null && !attUrl.isEmpty()) {
                    attachment = new ContentAttachment(
                        attId != null ? attId : "att-" + System.currentTimeMillis(),
                        attName != null ? attName : "attachment.jpg",
                        attUrl,
                        attType != null ? attType : "image/jpeg",
                        1024
                    );
                }
            }

            User author = new User("user-" + username.toLowerCase().replaceAll("[^a-z0-9]", ""), 
                                   username, "0001", avatarColor, null, "online", false, "Member");

            MessagePostingResult result = messageService.postMessage(channelId, author, content, attachment);
            sendJsonResponse(exchange, 200, result.toJson());
        }
    }

    private class ImageUploadHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                handleCorsPreflight(exchange);
                return;
            }

            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            // [ChatApp] Validated PNG/JPG (max 5 MB, content-checked) upload for signed-in users.
            if (signedIn(exchange)) {
                platform.uploadHandler().handle(exchange);
                return;
            }

            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            byte[] fileBytes;
            String fileName = "image_" + System.currentTimeMillis() + ".png";
            String mime = "image/png";

            // Check if multipart or raw binary
            if (contentType != null && contentType.startsWith("multipart/form-data")) {
                String boundary = extractBoundary(contentType);
                byte[] rawBody;
                try (InputStream is = exchange.getRequestBody()) {
                    rawBody = is.readAllBytes();
                }
                MultipartResult mp = extractMultipartFile(rawBody, boundary);
                fileBytes = mp.bytes;
                if (mp.contentType != null && !mp.contentType.isEmpty()) {
                    mime = mp.contentType;
                }
                if (mp.fileName != null && !mp.fileName.isEmpty()) {
                    fileName = mp.fileName;
                }
            } else {
                // Raw binary upload
                try (InputStream is = exchange.getRequestBody()) {
                    fileBytes = is.readAllBytes();
                }
                if (contentType != null) mime = contentType;
            }

            String fileExt = mime.contains("jpeg") ? ".jpg" : (mime.contains("gif") ? ".gif" : (mime.contains("webp") ? ".webp" : ".png"));
            String savedFileName = "img_" + UUID.randomUUID().toString().substring(0, 8) + fileExt;
            Path savedPath = uploadDir.resolve(savedFileName);
            Files.write(savedPath, fileBytes);

            String publicUrl = "/uploads/" + savedFileName;
            ContentAttachment attachment = new ContentAttachment(
                "att-" + UUID.randomUUID().toString().substring(0, 8),
                fileName,
                publicUrl,
                mime,
                fileBytes.length
            );

            sendJsonResponse(exchange, 200, attachment.toJson());
        }

        private String extractBoundary(String contentType) {
            for (String part : contentType.split(";")) {
                part = part.trim();
                if (part.startsWith("boundary=")) {
                    return part.substring("boundary=".length()).replaceAll("^\"|\"$", "");
                }
            }
            return null;
        }

        private MultipartResult extractMultipartFile(byte[] body, String boundary) {
            MultipartResult result = new MultipartResult();
            result.bytes = body;
            if (boundary == null) return result;

            try {
                byte[] boundaryBytes = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
                int start = indexOf(body, boundaryBytes, 0);
                if (start == -1) return result;

                byte[] headerSep = "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
                int headerEnd = indexOf(body, headerSep, start);
                if (headerEnd == -1) return result;

                // Parse header lines
                String headerStr = new String(Arrays.copyOfRange(body, start, headerEnd), StandardCharsets.ISO_8859_1);
                Matcher fnMatcher = Pattern.compile("filename=\"([^\"]+)\"").matcher(headerStr);
                if (fnMatcher.find()) {
                    result.fileName = fnMatcher.group(1);
                }
                Matcher ctMatcher = Pattern.compile("Content-Type:\\s*([^\\r\\n]+)", Pattern.CASE_INSENSITIVE).matcher(headerStr);
                if (ctMatcher.find()) {
                    result.contentType = ctMatcher.group(1).trim();
                }

                int contentStart = headerEnd + 4;
                int nextBoundary = indexOf(body, boundaryBytes, contentStart);
                if (nextBoundary == -1) return result;

                int contentEnd = nextBoundary - 2; // Trim \r\n
                if (contentEnd <= contentStart) return result;

                result.bytes = Arrays.copyOfRange(body, contentStart, contentEnd);
                return result;
            } catch (Exception e) {
                return result;
            }
        }

        private int indexOf(byte[] data, byte[] pattern, int start) {
            outer:
            for (int i = start; i < data.length - pattern.length + 1; i++) {
                for (int j = 0; j < pattern.length; j++) {
                    if (data[i + j] != pattern[j]) continue outer;
                }
                return i;
            }
            return -1;
        }
    }

    private static class MultipartResult {
        byte[] bytes;
        String fileName;
        String contentType;
    }

    private class EventsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                handleCorsPreflight(exchange);
                return;
            }
            eventBroadcaster.addClient(exchange);
        }
    }

    public String getActiveContext() {
        if (messageService != null && messageService.getModerationService() instanceof CompositeModerationService composite) {
            return composite.getActiveContext();
        }
        return "standard";
    }

    public void setActiveContext(String context) {
        if (messageService != null && messageService.getModerationService() instanceof CompositeModerationService composite) {
            composite.setActiveContext(context);
        }
    }

    private class ThresholdsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                handleCorsPreflight(exchange);
                return;
            }

            String ctx = getActiveContext();
            double toxicBlock = "academic".equals(ctx) ? 0.85 : "friendly".equals(ctx) ? 0.999 : 0.990;
            double toxicReview = "academic".equals(ctx) ? 0.35 : "friendly".equals(ctx) ? 0.985 : 0.500;
            double threatBlock = "academic".equals(ctx) ? 0.80 : "friendly".equals(ctx) ? 0.985 : 0.950;
            double threatReview = "academic".equals(ctx) ? 0.30 : "friendly".equals(ctx) ? 0.750 : 0.500;
            double insultBlock = "academic".equals(ctx) ? 0.80 : "friendly".equals(ctx) ? 0.990 : 0.944;
            double insultReview = "academic".equals(ctx) ? 0.30 : "friendly".equals(ctx) ? 0.975 : 0.500;
            double hateBlock = "academic".equals(ctx) ? 0.80 : "friendly".equals(ctx) ? 0.975 : 0.950;
            double hateReview = "academic".equals(ctx) ? 0.30 : "friendly".equals(ctx) ? 0.700 : 0.500;

            String json = "{" +
                "\"activeContext\":\"" + ctx + "\"," +
                "\"matrix\":[" +
                    "{\"category\":\"Toxic\",\"accept\":\"Below " + String.format(Locale.US, "%.2f", toxicReview) + "\",\"review\":\"" + String.format(Locale.US, "%.2f to below %.3f", toxicReview, toxicBlock) + "\",\"reject\":\"" + String.format(Locale.US, "%.3f and above", toxicBlock) + "\",\"reviewMin\":" + toxicReview + ",\"rejectMin\":" + toxicBlock + "}," +
                    "{\"category\":\"Threat\",\"accept\":\"Below " + String.format(Locale.US, "%.2f", threatReview) + "\",\"review\":\"" + String.format(Locale.US, "%.2f to below %.3f", threatReview, threatBlock) + "\",\"reject\":\"" + String.format(Locale.US, "%.3f and above", threatBlock) + "\",\"reviewMin\":" + threatReview + ",\"rejectMin\":" + threatBlock + "}," +
                    "{\"category\":\"Insult\",\"accept\":\"Below " + String.format(Locale.US, "%.2f", insultReview) + "\",\"review\":\"" + String.format(Locale.US, "%.2f to below %.3f", insultReview, insultBlock) + "\",\"reject\":\"" + String.format(Locale.US, "%.3f and above", insultBlock) + "\",\"reviewMin\":" + insultReview + ",\"rejectMin\":" + insultBlock + "}," +
                    "{\"category\":\"Identity hate\",\"accept\":\"Below " + String.format(Locale.US, "%.2f", hateReview) + "\",\"review\":\"" + String.format(Locale.US, "%.2f to below %.3f", hateReview, hateBlock) + "\",\"reject\":\"" + String.format(Locale.US, "%.3f and above", hateBlock) + "\",\"reviewMin\":" + hateReview + ",\"rejectMin\":" + hateBlock + "}" +
                "]," +
                "\"imagePolicy\":{" +
                    "\"moderated\":true," +
                    "\"description\":\"All image content is processed via EasyOCR to extract embedded text, which is dynamically evaluated through the active multi-tier neural text pipeline.\"" +
                "}" +
            "}";

            sendJsonResponse(exchange, 200, json);
        }
    }

    private class ContextHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                handleCorsPreflight(exchange);
                return;
            }

            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String requestedContext = "standard";
                Matcher m = Pattern.compile("\"context\"\\s*:\\s*\"([^\"]+)\"").matcher(body);
                if (m.find()) {
                    requestedContext = m.group(1).trim().toLowerCase();
                }

                if (!List.of("academic", "standard", "friendly").contains(requestedContext)) {
                    sendJsonResponse(exchange, 400, "{\"error\":\"Invalid context. Valid options: academic, standard, friendly\"}");
                    return;
                }

                setActiveContext(requestedContext);

                // Asynchronously sync with Python API
                final String finalContext = requestedContext;
                Thread.ofVirtual().start(() -> {
                    try {
                        HttpClient client = HttpClient.newBuilder()
                                .version(HttpClient.Version.HTTP_1_1)
                                .connectTimeout(Duration.ofSeconds(2))
                                .build();
                        String pyUrl = System.getenv("PYTHON_MODEL_BASE_URL");
                        if (pyUrl == null || pyUrl.isBlank()) pyUrl = System.getProperty("conmod.model.url", "http://127.0.0.1:8000");
                        pyUrl = pyUrl.replaceAll("/+$", "");
                        HttpRequest req = HttpRequest.newBuilder(URI.create(pyUrl + "/api/context"))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"context\":\"" + finalContext + "\"}"))
                                .build();
                        client.send(req, HttpResponse.BodyHandlers.discarding());
                    } catch (Exception ignored) {}
                });

                // Broadcast context update to all open client sessions
                String eventPayload = "{\"activeContext\":\"" + requestedContext + "\"}";
                eventBroadcaster.broadcast("context_updated", eventPayload);

                sendJsonResponse(exchange, 200, "{\"status\":\"success\",\"activeContext\":\"" + requestedContext + "\"}");
                return;
            }

            // GET
            String ctx = getActiveContext();
            String json = "{" +
                "\"activeContext\":\"" + ctx + "\"," +
                "\"contexts\":{" +
                    "\"academic\":{\"id\":\"academic\",\"name\":\"Academic (Strict)\",\"badge\":\"🎓 Academic\",\"description\":\"Zero tolerance for toxicity, insults, or harassment.\"}," +
                    "\"standard\":{\"id\":\"standard\",\"name\":\"Standard (Balanced)\",\"badge\":\"🛡️ Standard\",\"description\":\"Calibrated baseline community moderation.\"}," +
                    "\"friendly\":{\"id\":\"friendly\",\"name\":\"Friendly (Relaxed)\",\"badge\":\"☕ Friendly\",\"description\":\"Relaxed thresholds for casual banter and gaming.\"}" +
                "}" +
            "}";
            sendJsonResponse(exchange, 200, json);
        }
    }

    private class StatsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                handleCorsPreflight(exchange);
                return;
            }
            sendJsonResponse(exchange, 200, messageService.getStatsJson());
        }
    }

    // --- Dedicated Moderation Queue Handlers for JavaFX Desktop App ---

    private class ModerationQueueHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                handleCorsPreflight(exchange);
                return;
            }

            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            Map<String, String> query = parseQueryParams(exchange.getRequestURI().getQuery());
            String status = query.getOrDefault("status", "PENDING");
            sendJsonResponse(exchange, 200, messageService.getQueueService().toJson(status));
        }
    }

    private class ModerationReviewHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                handleCorsPreflight(exchange);
                return;
            }

            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            // [ChatApp] Staff decision with the signed-in moderator's identity; refuses items that
            // were already handled and mirrors the result to the sender's message status.
            if (signedIn(exchange)) {
                platform.reviewHandler().handle(exchange);
                return;
            }

            String body = readRequestBody(exchange);
            String reviewId = extractJsonString(body, "reviewId");
            if (reviewId == null || reviewId.isEmpty()) {
                reviewId = extractJsonString(body, "id");
            }
            String action = extractJsonString(body, "action");
            String moderator = extractJsonString(body, "moderator");
            if (moderator == null || moderator.isEmpty()) moderator = "Admin";
            String note = extractJsonString(body, "note");

            if (reviewId == null || action == null) {
                sendJsonResponse(exchange, 400, "{\"error\":\"Missing reviewId or action (APPROVE/REJECT)\"}");
                return;
            }

            ReviewItem item;
            if ("APPROVE".equalsIgnoreCase(action)) {
                item = messageService.approveMessage(reviewId, moderator, note);
            } else if ("REJECT".equalsIgnoreCase(action)) {
                item = messageService.rejectMessage(reviewId, moderator, note);
            } else {
                sendJsonResponse(exchange, 400, "{\"error\":\"Invalid action. Must be APPROVE or REJECT\"}");
                return;
            }

            if (item == null) {
                sendJsonResponse(exchange, 404, "{\"error\":\"Review item not found with id: " + reviewId + "\"}");
                return;
            }

            // [ChatApp] Keep the sender's status list in sync even on the legacy path.
            if (platform != null) {
                platform.sendMessages().afterLegacyReview(item, moderator);
            }

            sendJsonResponse(exchange, 200, "{\"success\":true,\"action\":\"" + action.toUpperCase() + "\",\"item\":" + item.toJson() + "}");
        }
    }

    private static String extractJsonString(String json, String key) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"");
        Matcher m = p.matcher(json);
        if (m.find()) {
            return m.group(1);
        }
        return null;
    }
}
