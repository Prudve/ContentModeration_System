package com.conmod.discord.util;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;

/*
 * READ ME FIRST - WebHelpers.java
 * ------------------------------------------------------------
 * Small helpers shared by all of Krishna's Discord features.
 *
 * Nothing here is specific to chat. These are the tools the other files use to read and write JSON,
 * answer HTTP requests in one consistent way, and keep an audit log.
 *
 * SRS: supports every use case
 *
 * Classes in this file, in reading order (each is a normal class, nested to keep the file count low):
 *   1. Json                       builds JSON text and reads JSON request bodies (no external library needed)
 *   2. HttpStatusException        common interface for our error types, so they all become the same JSON error
 *   3. HttpUtil                   small HTTP helpers: send JSON, read a body with a size limit, cookies, redirects
 *   4. JsonRoute                  base class for every new endpoint; turns exceptions into {"success":false,...}
 *   5. AuditTrail                 append-only log of who did what (discord_platform/data/discord_audit.jsonl)
 *
 * How it connects: Used by LoginSystem, DiscordMessages, DiscordModeration and DiscordPlatform.
 *
 * Owner: Krishna Naduviledath Shijil (Group 7).
 */
public final class WebHelpers {

    private WebHelpers() {
        // Only a container for the classes below; never instantiated.
    }

    // ============================================================================================
    // 1 of 5: Json
    // builds JSON text and reads JSON request bodies (no external library needed)
    // ============================================================================================
    /**
     * Tiny dependency-free JSON helper used by the messaging and auth modules.
     *
     * The rest of the platform builds JSON by hand with StringBuilder. This helper keeps
     * that "zero external JARs" rule but removes the repeated escape() methods and adds a
     * real parser for the flat request bodies the new endpoints accept, e.g.
     * {"username":"alice","password":"x","remember":true}.
     *
     * Owner: Krishna Naduviledath Shijil (Discord platform).
     */
    public static final class Json {

        private Json() {}

        /** Anything that can serialise itself to a JSON value. */
        public interface Jsonable {
            String toJson();
        }

        /** A pre-built JSON fragment that must be inserted without quoting. */
        public static final class Raw {
            private final String json;
            public Raw(String json) { this.json = json == null ? "null" : json; }
            @Override public String toString() { return json; }
        }

        public static Raw raw(String json) {
            return new Raw(json);
        }

        /** Escapes a Java string for use inside a JSON string literal. */
        public static String escape(String s) {
            if (s == null) return "";
            StringBuilder sb = new StringBuilder(s.length() + 16);
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"':  sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
                    case '\b': sb.append("\\b"); break;
                    case '\f': sb.append("\\f"); break;
                    default:
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                }
            }
            return sb.toString();
        }

        /** Returns a quoted JSON string, or the literal null. */
        public static String quote(String s) {
            return s == null ? "null" : "\"" + escape(s) + "\"";
        }

        /** Serialises a single value (String, Number, Boolean, Raw, Jsonable, Collection, Map, null). */
        public static String value(Object v) {
            if (v == null) return "null";
            if (v instanceof Raw) return v.toString();
            if (v instanceof Jsonable) return ((Jsonable) v).toJson();
            if (v instanceof String) return quote((String) v);
            if (v instanceof Enum) return quote(((Enum<?>) v).name());
            if (v instanceof Boolean) return v.toString();
            if (v instanceof Number) {
                double d = ((Number) v).doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d)) return "null";
                return v.toString();
            }
            if (v instanceof Collection) {
                StringBuilder sb = new StringBuilder("[");
                int i = 0;
                for (Object item : (Collection<?>) v) {
                    if (i++ > 0) sb.append(',');
                    sb.append(value(item));
                }
                return sb.append(']').toString();
            }
            if (v instanceof Map) {
                Obj o = obj();
                for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                    o.put(String.valueOf(e.getKey()), e.getValue());
                }
                return o.toString();
            }
            return quote(v.toString());
        }

        public static Obj obj() {
            return new Obj();
        }

        /** Fluent JSON object builder that preserves insertion order. */
        public static final class Obj implements Jsonable {
            private final StringBuilder sb = new StringBuilder("{");
            private boolean first = true;

            public Obj put(String key, Object v) {
                if (!first) sb.append(',');
                first = false;
                sb.append(quote(key)).append(':').append(value(v));
                return this;
            }

            @Override public String toJson() { return sb.toString() + "}"; }
            @Override public String toString() { return toJson(); }
        }

        // ------------------------------------------------------------------
        // Parser for JSON request bodies: objects (nested objects become Maps),
        // strings, numbers, booleans and null. Arrays are skipped safely rather
        // than rejected so that clients may send extra fields we do not use.
        // ------------------------------------------------------------------

        public static Map<String, Object> parseObject(String text) {
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("Request body must be a JSON object");
            }
            Parser p = new Parser(text);
            Map<String, Object> result = p.readObject();
            p.skipWs();
            if (!p.atEnd()) throw new IllegalArgumentException("Unexpected trailing characters in JSON");
            return result;
        }

        /** Returns a nested object as a Map, or an empty map. */
        @SuppressWarnings("unchecked")
        public static Map<String, Object> child(Map<String, Object> m, String key) {
            Object v = m.get(key);
            return v instanceof Map ? (Map<String, Object>) v : new LinkedHashMap<>();
        }

        /** Convenience accessor: returns the trimmed string value or null. */
        public static String str(Map<String, Object> m, String key) {
            Object v = m.get(key);
            if (v == null) return null;
            return String.valueOf(v).trim();
        }

        private static final class Parser {
            private final String s;
            private int i;

            Parser(String s) { this.s = s; }

            boolean atEnd() { return i >= s.length(); }

            void skipWs() {
                while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
            }

            char peek() {
                if (atEnd()) throw new IllegalArgumentException("Unexpected end of JSON");
                return s.charAt(i);
            }

            void expect(char c) {
                skipWs();
                if (peek() != c) throw new IllegalArgumentException("Expected '" + c + "' at position " + i);
                i++;
            }

            Map<String, Object> readObject() {
                Map<String, Object> map = new LinkedHashMap<>();
                expect('{');
                skipWs();
                if (peek() == '}') { i++; return map; }
                while (true) {
                    skipWs();
                    String key = readString();
                    expect(':');
                    skipWs();
                    map.put(key, readValue());
                    skipWs();
                    char c = peek();
                    i++;
                    if (c == '}') return map;
                    if (c != ',') throw new IllegalArgumentException("Expected ',' or '}' at position " + (i - 1));
                }
            }

            Object readValue() {
                char c = peek();
                if (c == '"') return readString();
                if (c == '{') return readObject();
                if (c == '[') { skipContainer('[', ']'); return null; }
                if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
                if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
                if (s.startsWith("null", i)) { i += 4; return null; }
                int start = i;
                while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
                if (start == i) throw new IllegalArgumentException("Invalid JSON value at position " + i);
                String num = s.substring(start, i);
                try {
                    if (num.contains(".") || num.contains("e") || num.contains("E")) return Double.parseDouble(num);
                    return Long.parseLong(num);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid number: " + num);
                }
            }

            void skipContainer(char open, char close) {
                int depth = 0;
                boolean inString = false;
                for (; i < s.length(); i++) {
                    char c = s.charAt(i);
                    if (inString) {
                        if (c == '\\') i++;
                        else if (c == '"') inString = false;
                    } else if (c == '"') {
                        inString = true;
                    } else if (c == open) {
                        depth++;
                    } else if (c == close) {
                        depth--;
                        if (depth == 0) { i++; return; }
                    }
                }
                throw new IllegalArgumentException("Unterminated JSON container");
            }

            String readString() {
                skipWs();
                if (peek() != '"') throw new IllegalArgumentException("Expected string at position " + i);
                i++;
                StringBuilder sb = new StringBuilder();
                while (true) {
                    if (atEnd()) throw new IllegalArgumentException("Unterminated string");
                    char c = s.charAt(i++);
                    if (c == '"') return sb.toString();
                    if (c != '\\') { sb.append(c); continue; }
                    if (atEnd()) throw new IllegalArgumentException("Bad escape");
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (i + 4 > s.length()) throw new IllegalArgumentException("Bad unicode escape");
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                            break;
                        default: throw new IllegalArgumentException("Bad escape \\" + e);
                    }
                }
            }
        }
    }

    // ============================================================================================
    // 2 of 5: HttpStatusException
    // common interface for our error types, so they all become the same JSON error
    // ============================================================================================
    /**
     * Implemented by the custom exceptions of the login and Discord features so a single route
     * base class ({@link JsonRoute}) can turn any of them into a consistent JSON error response.
     *
     * Owner: Krishna Naduviledath Shijil.
     */
    public static interface HttpStatusException {
        int getHttpStatus();

        String getCode();

        String getMessage();

        /** Seconds the client should wait before retrying (0 = not applicable). */
        default long getRetryAfterSeconds() {
            return 0;
        }
    }

    // ============================================================================================
    // 3 of 5: HttpUtil
    // small HTTP helpers: send JSON, read a body with a size limit, cookies, redirects
    // ============================================================================================
    /**
     * Shared HTTP helpers for the auth and messaging handlers.
     * Keeps request-size limits, JSON responses, cookies and redirects in one place.
     *
     * Owner: Krishna Naduviledath Shijil (Discord platform).
     */
    public static final class HttpUtil {

        /** JSON request bodies larger than this are rejected (prevents memory abuse). */
        public static final int MAX_JSON_BODY_BYTES = 64 * 1024;

        private HttpUtil() {}

        /** Thrown when a request is malformed; carries the HTTP status to return. */
        public static class HttpError extends RuntimeException implements HttpStatusException {

            private static final long serialVersionUID = 1L;
            private final int status;
            private final String code;

            public HttpError(int status, String code, String message) {
                super(message);
                this.status = status;
                this.code = code;
            }

            public int getStatus() { return status; }
            @Override public int getHttpStatus() { return status; }
            @Override public String getCode() { return code; }
        }

        public static void sendJson(HttpExchange ex, int status, String json) throws IOException {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }

        public static void sendError(HttpExchange ex, int status, String code, String message) throws IOException {
            sendJson(ex, status, Json.obj().put("success", false).put("error", code).put("message", message).toJson());
        }

        public static void sendError(HttpExchange ex, HttpError err) throws IOException {
            sendError(ex, err.getStatus(), err.getCode(), err.getMessage());
        }

        public static void redirect(HttpExchange ex, String location) throws IOException {
            ex.getResponseHeaders().set("Location", location);
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        }

        /** Reads the body up to {@code limit} bytes; larger bodies raise a 413 HttpError. */
        public static byte[] readBody(HttpExchange ex, int limit) throws IOException {
            try (InputStream is = ex.getRequestBody(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > limit) {
                        throw new HttpError(413, "PAYLOAD_TOO_LARGE", "Request body exceeds " + limit + " bytes");
                    }
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        }

        public static Map<String, Object> readJsonObject(HttpExchange ex) throws IOException {
            String body = new String(readBody(ex, MAX_JSON_BODY_BYTES), StandardCharsets.UTF_8);
            try {
                return Json.parseObject(body);
            } catch (IllegalArgumentException e) {
                throw new HttpError(400, "INVALID_JSON", e.getMessage());
            }
        }

        public static Map<String, String> query(HttpExchange ex) {
            Map<String, String> map = new HashMap<>();
            String q = ex.getRequestURI().getRawQuery();
            if (q == null || q.isEmpty()) return map;
            for (String pair : q.split("&")) {
                if (pair.isEmpty()) continue;
                String[] kv = pair.split("=", 2);
                String k = URLDecoder.decode(kv[0], StandardCharsets.UTF_8);
                String v = kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "";
                map.put(k, v);
            }
            return map;
        }

        /** Returns the value of a cookie from the request, or null. */
        public static String cookie(HttpExchange ex, String name) {
            for (String header : ex.getRequestHeaders().getOrDefault("Cookie", java.util.List.of())) {
                for (String part : header.split(";")) {
                    String[] kv = part.trim().split("=", 2);
                    if (kv.length == 2 && kv[0].equals(name)) return kv[1];
                }
            }
            return null;
        }

        public static void setCookie(HttpExchange ex, String name, String value, long maxAgeSeconds) {
            String cookie = name + "=" + value + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + maxAgeSeconds;
            ex.getResponseHeaders().add("Set-Cookie", cookie);
        }

        public static void clearCookie(HttpExchange ex, String name) {
            ex.getResponseHeaders().add("Set-Cookie", name + "=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0");
        }

        public static boolean isMethod(HttpExchange ex, String method) {
            return method.equalsIgnoreCase(ex.getRequestMethod());
        }

        /** Ensures the request uses the expected method, otherwise raises 405. */
        public static void requireMethod(HttpExchange ex, String method) {
            if (!isMethod(ex, method)) {
                throw new HttpError(405, "METHOD_NOT_ALLOWED", "Use " + method + " for this endpoint");
            }
        }

        public static String clientAddress(HttpExchange ex) {
            return ex.getRemoteAddress() != null && ex.getRemoteAddress().getAddress() != null
                    ? ex.getRemoteAddress().getAddress().getHostAddress()
                    : "unknown";
        }
    }

    // ============================================================================================
    // 4 of 5: JsonRoute
    // base class for every new endpoint; turns exceptions into {"success":false,...}
    // ============================================================================================
    /**
     * Base class for the new JSON endpoints (Template Method pattern): subclasses implement
     * {@link #handleJson(HttpExchange)} and this class turns every custom exception into a
     * consistent JSON error: {"success":false,"error":CODE,"message":"..."}.
     * Unexpected exceptions become a 500 without leaking stack traces to the browser.
     *
     * Owner: Krishna Naduviledath Shijil.
     */
    public static abstract class JsonRoute implements HttpHandler {

        @Override
        public final void handle(HttpExchange ex) throws IOException {
            try {
                if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                    ex.getResponseHeaders().set("Allow", "GET, POST, OPTIONS");
                    ex.sendResponseHeaders(204, -1);
                    return;
                }
                handleJson(ex);
            } catch (RuntimeException e) {
                if (e instanceof HttpStatusException) {
                    HttpStatusException h = (HttpStatusException) e;
                    if (h.getRetryAfterSeconds() > 0) {
                        ex.getResponseHeaders().set("Retry-After", Long.toString(h.getRetryAfterSeconds()));
                    }
                    HttpUtil.sendJson(ex, h.getHttpStatus(), Json.obj()
                            .put("success", false)
                            .put("error", h.getCode())
                            .put("message", h.getMessage())
                            .put("retryAfterSeconds", h.getRetryAfterSeconds() > 0 ? h.getRetryAfterSeconds() : null)
                            .toJson());
                } else {
                    System.err.println("[" + getClass().getSimpleName() + "] Unexpected error: " + e);
                    e.printStackTrace();
                    HttpUtil.sendError(ex, 500, "INTERNAL_ERROR", "Something went wrong. Please try again.");
                }
            } finally {
                ex.close();
            }
        }

        protected abstract void handleJson(HttpExchange ex) throws IOException;
    }

    // ============================================================================================
    // 5 of 5: AuditTrail
    // append-only log of who did what (discord_platform/data/discord_audit.jsonl)
    // ============================================================================================
    /**
     * Append-only audit trail for Discord-side actions (sign-in attempts, reports,
     * appeals, removals, restorations, mutes).
     *
     * Every entry is written as one JSON line to {@code discord_platform/data/discord_audit.jsonl}
     * and the latest entries are also kept in memory for the staff portal. The application
     * exposes no API to edit or delete entries (SRS 4.2 "Audit trail").
     *
     * Owner: Krishna Naduviledath Shijil (Discord platform).
     */
    public static class AuditTrail {

        private static final int MEMORY_LIMIT = 500;

        private final Path file;
        private final Deque<String> recent = new ConcurrentLinkedDeque<>();

        /** @param file JSONL file to append to; pass null for memory-only (used by unit tests). */
        public AuditTrail(Path file) {
            this.file = file;
            if (file != null) {
                try {
                    Files.createDirectories(file.getParent());
                } catch (IOException e) {
                    System.err.println("[AuditTrail] Cannot create audit directory: " + e.getMessage());
                }
            }
        }

        /**
         * Records one action.
         *
         * @param actor  username (or "system") that performed the action
         * @param action short verb such as LOGIN_FAILED, REPORT_CREATED, MESSAGE_REMOVED
         * @param target id of the affected object (message, appeal, account...)
         * @param detail free-text explanation / reviewer note
         */
        public void record(String actor, String action, String target, String detail) {
            String line = Json.obj()
                    .put("time", Instant.now().toString())
                    .put("actor", actor)
                    .put("action", action)
                    .put("target", target)
                    .put("detail", detail)
                    .toJson();

            recent.addFirst(line);
            while (recent.size() > MEMORY_LIMIT) recent.pollLast();

            if (file == null) return;
            synchronized (this) {
                try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                    w.write(line);
                    w.newLine();
                } catch (IOException e) {
                    System.err.println("[AuditTrail] Failed to write audit entry: " + e.getMessage());
                }
            }
        }

        /** Most recent entries first, as raw JSON strings. */
        public List<String> recentEntries(int limit) {
            List<String> out = new ArrayList<>();
            for (String s : recent) {
                if (out.size() >= limit) break;
                out.add(s);
            }
            return Collections.unmodifiableList(out);
        }
    }
}
