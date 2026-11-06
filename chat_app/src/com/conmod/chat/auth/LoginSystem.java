package com.conmod.chat.auth;

import com.conmod.chat.auth.UserAccounts.*;
import com.conmod.chat.service.SupabaseGateway;
import com.conmod.chat.util.WebHelpers.AuditTrail;
import com.conmod.chat.util.WebHelpers.HttpStatusException;
import com.conmod.chat.util.WebHelpers.HttpUtil;
import com.conmod.chat.util.WebHelpers.Json;
import com.conmod.chat.util.WebHelpers.JsonRoute;
import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/*
 * READ ME FIRST - LoginSystem.java
 * ------------------------------------------------------------
 * Signing in, staying signed in, and keeping pages private.
 *
 * Handles the login form (with the 3-tries / 5-minute lock), the session cookie that keeps you
 * signed in, logout, change password, and the filter that blocks pages and APIs you may not use.
 *
 * SRS: U1 Login (SRS F1, F17, 4.2)
 *
 * Classes in this file, in reading order (each is a normal class, nested to keep the file count low):
 *   1. Session                    a signed-in visit; its random token is stored in the CONMOD_SESSION cookie
 *   2. AuthException              error for login problems (wrong password, locked, not allowed...) with its HTTP code
 *   3. AuthService                the login rules: role must match, lock after 3 failures, change password, logout
 *   4. AuthFilter                 runs before every request: no session -> login page / 401; not staff -> 403
 *   5. AuthRoutes                 the /api/auth/login, /logout, /me and /change-password endpoints
 *
 * How it connects: ChatPlatform creates AuthService and puts an AuthFilter on every route of ChatHttpServer.
 *
 * Owner: Engineering Team (Group 7).
 */
public final class LoginSystem {

    private LoginSystem() {
        // Only a container for the classes below; never instantiated.
    }

    // ============================================================================================
    // 1 of 5: Session
    // a signed-in visit; its random token is stored in the CONMOD_SESSION cookie
    // ============================================================================================
    /**
     * A signed-in session. The opaque token is sent to the browser as an HttpOnly cookie
     * ({@code CONMOD_SESSION}) and may also be supplied as {@code Authorization: Bearer <token>}
     * by non-browser clients such as the JavaFX moderator app.
     *
     * Owner: Engineering Team (U1 Login - session persistence).
     */
    public static class Session implements Json.Jsonable {

        private final String token;
        private final Account account;
        private final Portal portal;
        private final long createdAt;
        private volatile long lastSeenAt;

        Session(String token, Account account, Portal portal) {
            this.token = token;
            this.account = account;
            this.portal = portal;
            this.createdAt = System.currentTimeMillis();
            this.lastSeenAt = createdAt;
        }

        public String getToken() { return token; }
        public Account getAccount() { return account; }
        public Portal getPortal() { return portal; }
        public long getCreatedAt() { return createdAt; }
        public long getLastSeenAt() { return lastSeenAt; }

        void touch() { lastSeenAt = System.currentTimeMillis(); }

        boolean isExpired(long now, long absoluteTtlMs, long idleTtlMs) {
            return now - createdAt > absoluteTtlMs || now - lastSeenAt > idleTtlMs;
        }

        /** Session info for the client. The token itself is not echoed back. */
        @Override
        public String toJson() {
            return Json.obj()
                    .put("account", account)
                    .put("portal", portal.name())
                    .put("landingPage", portal.getLandingPage())
                    .put("createdAt", Instant.ofEpochMilli(createdAt).toString())
                    .toJson();
        }
    }

    // ============================================================================================
    // 2 of 5: AuthException
    // error for login problems (wrong password, locked, not allowed...) with its HTTP code
    // ============================================================================================
    /**
     * Custom checked-style exception for authentication failures (SRS 5.1 "Exception handling").
     * Each failure carries a {@link Reason} so the HTTP layer can choose the status code and
     * the login screen can show the correct alert.
     *
     * Owner: Engineering Team (U1 Login).
     */
    public static class AuthException extends RuntimeException implements HttpStatusException {

        private static final long serialVersionUID = 1L;

        public enum Reason {
            /** Wrong username, password or selected role. Deliberately vague. */
            INVALID_CREDENTIALS(401),
            /** Three failed attempts: account locked for five minutes. */
            ACCOUNT_LOCKED(423),
            /** Account deactivated by an Admin. */
            ACCOUNT_DISABLED(403),
            /** A User tried to open the staff-only portal. */
            PORTAL_DENIED(403),
            /** Missing or expired session. */
            NOT_AUTHENTICATED(401),
            /** Signed in but the role is not allowed for the route. */
            FORBIDDEN(403),
            /** Change-password input failed validation. */
            WEAK_PASSWORD(400),
            /** Missing fields etc. */
            BAD_REQUEST(400);

            private final int httpStatus;

            Reason(int httpStatus) {
                this.httpStatus = httpStatus;
            }

            public int getHttpStatus() {
                return httpStatus;
            }
        }

        private final Reason reason;
        private final long retryAfterSeconds;

        public AuthException(Reason reason, String message) {
            this(reason, message, 0);
        }

        public AuthException(Reason reason, String message, long retryAfterSeconds) {
            super(message);
            this.reason = reason;
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public Reason getReason() {
            return reason;
        }

        @Override
        public int getHttpStatus() {
            return reason.getHttpStatus();
        }

        @Override
        public String getCode() {
            return reason.name();
        }

        /** Seconds until a locked account may try again (0 when not applicable). */
        public long getRetryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    // ============================================================================================
    // 3 of 5: AuthService
    // the login rules: role must match, lock after 3 failures, change password, logout
    // ============================================================================================
    /**
     * Sign-in, lockout, sessions and password changes (SRS U1 / F1 / F17 / 4.2).
     *
     * <ul>
     *   <li>Login with role selection: the selected role must match the account's role.</li>
     *   <li>Wrong credentials raise an alert; 3 consecutive failures lock the username for 5 minutes.</li>
     *   <li>Chat (chat) portal admits every role; staff portal admits Moderator/Admin only.</li>
     *   <li>Sessions persist across page reloads (cookie) for up to 8 hours, 2 hours idle.</li>
     *   <li>Change Password verifies the current password and stores a new PBKDF2 hash.</li>
     *   <li>Every failed attempt, lockout, denial, login, logout and password change is audited.</li>
     * </ul>
     *
     * Owner: Engineering Team (U1 Login).
     */
    public static class AuthService {

        public static final int MAX_FAILED_ATTEMPTS = 3;
        public static final long LOCK_DURATION_MS = 5 * 60 * 1000L;
        public static final long SESSION_ABSOLUTE_TTL_MS = 8 * 60 * 60 * 1000L;
        public static final long SESSION_IDLE_TTL_MS = 2 * 60 * 60 * 1000L;

        private static final SecureRandom RANDOM = new SecureRandom();

        private final AccountRepository accounts;
        private final AuditTrail audit;
        private final LongSupplier clock;
        private final Map<String, Session> sessions = new ConcurrentHashMap<>();
        private final Map<String, AttemptState> attempts = new ConcurrentHashMap<>();

        /** Tracks consecutive failures per username (also for unknown names, to avoid user enumeration). */
        private static final class AttemptState {
            int failures;
            long lockedUntil;
        }

        public AuthService(AccountRepository accounts, AuditTrail audit) {
            this(accounts, audit, System::currentTimeMillis);
        }

        /** Constructor with an injectable clock so lockout expiry can be unit-tested. */
        public AuthService(AccountRepository accounts, AuditTrail audit, LongSupplier clock) {
            this.accounts = accounts;
            this.audit = audit;
            this.clock = clock;
        }

        public AccountRepository getAccounts() {
            return accounts;
        }

        // ------------------------------------------------------------------ login

        public Session login(String username, char[] password, Role selectedRole, Portal portal, String clientIp) {
            try {
                if (username == null || username.isBlank() || password == null || password.length == 0) {
                    throw new AuthException(AuthException.Reason.BAD_REQUEST, "Enter your username and password.");
                }
                if (selectedRole == null) {
                    throw new AuthException(AuthException.Reason.BAD_REQUEST, "Select a role: User, Moderator or Admin.");
                }
                String key = username.trim().toLowerCase();
                ensureNotLocked(key, username);

                Optional<Account> found = accounts.findByUsernameOrEmail(username);
                boolean ok = found.isPresent()
                        && found.get().matchesPassword(password)
                        && found.get().getRole() == selectedRole;

                if (!ok) {
                    registerFailure(key, username, clientIp);
                    // registerFailure throws ACCOUNT_LOCKED on the 3rd failure.
                    int left = MAX_FAILED_ATTEMPTS - attempts.get(key).failures;
                    throw new AuthException(AuthException.Reason.INVALID_CREDENTIALS,
                            "Wrong username, password or role. " + left + " attempt(s) left before a 5-minute lock.");
                }

                Account account = found.get();
                if (!account.isActive()) {
                    audit.record(account.getUsername(), "LOGIN_DISABLED_ACCOUNT", account.getId(), "ip=" + clientIp);
                    throw new AuthException(AuthException.Reason.ACCOUNT_DISABLED,
                            "This account has been deactivated. Contact an administrator.");
                }

                attempts.remove(key);

                Portal target = portal == null ? Portal.CHAT : portal;
                if (!target.admits(account.getRole())) {
                    audit.record(account.getUsername(), "STAFF_PORTAL_DENIED", account.getId(), "ip=" + clientIp);
                    throw new AuthException(AuthException.Reason.PORTAL_DENIED,
                            "The Moderation Dashboard is for Moderators and Admins only. Use the Chat portal.");
                }

                Session session = new Session(newToken(), account, target);
                sessions.put(session.getToken(), session);
                audit.record(account.getUsername(), "LOGIN_SUCCESS", account.getId(),
                        "portal=" + target + " role=" + account.getRole() + " ip=" + clientIp);
                SupabaseGateway.getInstance().syncProfile(account);
                return session;
            } finally {
                if (password != null) Arrays.fill(password, '\0');
            }
        }

        /** Registers a new user with an email or username and signs them in directly. */
        public Session register(String username, String email, String displayName, char[] password,
                                Role role, Portal portal, String clientIp) {
            try {
                if ((username == null || username.isBlank()) && (email == null || email.isBlank())) {
                    throw new AuthException(AuthException.Reason.BAD_REQUEST, "Email address or username is required.");
                }
                if (password == null || password.length < 6) {
                    throw new AuthException(AuthException.Reason.WEAK_PASSWORD, "Password must be at least 6 characters.");
                }
                String em = email != null && !email.isBlank() ? email.trim().toLowerCase() : (username != null && username.contains("@") ? username.trim().toLowerCase() : null);
                String un = username != null && !username.isBlank() ? username.trim() : (em != null ? em.split("@")[0] : "user");
                if (em == null) em = un.toLowerCase() + "@conmod.com";

                Role targetRole = role == null ? Role.USER : role;
                Account account;
                try {
                    account = accounts.create(un, em, displayName, targetRole, password, "#5865F2");
                } catch (IllegalArgumentException e) {
                    throw new AuthException(AuthException.Reason.BAD_REQUEST, e.getMessage());
                }

                Portal target = portal == null ? Portal.CHAT : portal;
                if (!target.admits(account.getRole())) {
                    target = Portal.CHAT;
                }

                Session session = new Session(newToken(), account, target);
                sessions.put(session.getToken(), session);
                audit.record(account.getUsername(), "REGISTER_SUCCESS", account.getId(),
                        "portal=" + target + " role=" + account.getRole() + " ip=" + clientIp);
                SupabaseGateway.getInstance().syncProfile(account);
                return session;
            } finally {
                if (password != null) Arrays.fill(password, '\0');
            }
        }

        /** Authenticates or initiates a session via Supabase Auth (Email or Google OAuth). */
        public Session loginWithSupabase(String userId, String username, String email, Role role, Portal portal, String clientIp) {
            String uname = (username != null && !username.isBlank()) ? username.trim() : (email != null ? email.split("@")[0] : "user");
            String uid = (userId != null && !userId.isBlank()) ? userId : "sb-" + uname;
            Role finalRole = role == null ? Role.USER : role;

            Portal target = portal == null ? Portal.CHAT : portal;
            if (!target.admits(finalRole)) {
                audit.record(uname, "STAFF_PORTAL_DENIED", uid, "ip=" + clientIp);
                throw new AuthException(AuthException.Reason.PORTAL_DENIED,
                        "The Moderation Dashboard is for Moderators and Admins only. Use the Chat portal.");
            }

            Account account = accounts.registerExternal(uid, uname, uname, finalRole);
            if (!account.isActive()) {
                audit.record(account.getUsername(), "LOGIN_DISABLED_ACCOUNT", account.getId(), "ip=" + clientIp);
                throw new AuthException(AuthException.Reason.ACCOUNT_DISABLED,
                        "This account has been deactivated. Contact an administrator.");
            }

            Session session = new Session(newToken(), account, target);
            sessions.put(session.getToken(), session);
            audit.record(account.getUsername(), "SUPABASE_LOGIN_SUCCESS", account.getId(),
                    "portal=" + target + " role=" + account.getRole() + " ip=" + clientIp);
            return session;
        }

        private void ensureNotLocked(String key, String username) {
            AttemptState st = attempts.get(key);
            if (st == null) return;
            long now = clock.getAsLong();
            synchronized (st) {
                if (st.lockedUntil > now) {
                    long secs = Math.max(1, (st.lockedUntil - now + 999) / 1000);
                    throw new AuthException(AuthException.Reason.ACCOUNT_LOCKED,
                            "Too many failed attempts. Try again in " + formatDuration(secs) + ".", secs);
                }
                if (st.lockedUntil != 0 && st.lockedUntil <= now) {
                    // Lock expired: start counting again from zero.
                    st.lockedUntil = 0;
                    st.failures = 0;
                }
            }
        }

        private void registerFailure(String key, String username, String clientIp) {
            AttemptState st = attempts.computeIfAbsent(key, k -> new AttemptState());
            synchronized (st) {
                st.failures++;
                audit.record(username, "LOGIN_FAILED", key, "attempt=" + st.failures + " ip=" + clientIp);
                if (st.failures >= MAX_FAILED_ATTEMPTS) {
                    st.lockedUntil = clock.getAsLong() + LOCK_DURATION_MS;
                    audit.record(username, "ACCOUNT_LOCKED", key, "locked for 5 minutes after " + st.failures + " failures");
                    throw new AuthException(AuthException.Reason.ACCOUNT_LOCKED,
                            "Too many failed attempts. The account is locked for 5 minutes.", LOCK_DURATION_MS / 1000);
                }
            }
        }

        private static String formatDuration(long secs) {
            return secs >= 60 ? (secs / 60) + " min " + (secs % 60) + " s" : secs + " s";
        }

        // --------------------------------------------------------------- sessions

        /** Returns the live session for a token and refreshes its idle timer. */
        public Optional<Session> findSession(String token) {
            if (token == null || token.isBlank()) return Optional.empty();
            Session s = sessions.get(token);
            if (s == null) return Optional.empty();
            long now = clock.getAsLong();
            if (s.isExpired(now, SESSION_ABSOLUTE_TTL_MS, SESSION_IDLE_TTL_MS) || !s.getAccount().isActive()) {
                sessions.remove(token);
                return Optional.empty();
            }
            s.touch();
            return Optional.of(s);
        }

        public void logout(String token) {
            Session s = token == null ? null : sessions.remove(token);
            if (s != null) {
                audit.record(s.getAccount().getUsername(), "LOGOUT", s.getAccount().getId(), "portal=" + s.getPortal());
            }
        }

        /** Ends every session of an account (used after a password change or deactivation). */
        public void logoutEverywhere(String accountId, String keepToken) {
            sessions.values().removeIf(s -> s.getAccount().getId().equals(accountId) && !s.getToken().equals(keepToken));
        }

        public int activeSessionCount() {
            return sessions.size();
        }

        // --------------------------------------------------------- change password

        /**
         * Alternative flow A1: verify the current password and store a new one.
         * Wrong current passwords count towards the lockout like a failed login.
         */
        public void changePassword(String username, char[] currentPassword, char[] newPassword, String keepSessionToken) {
            try {
                if (username == null || currentPassword == null || newPassword == null) {
                    throw new AuthException(AuthException.Reason.BAD_REQUEST, "Username, current and new password are required.");
                }
                String key = username.trim().toLowerCase();
                ensureNotLocked(key, username);

                Optional<Account> found = accounts.findByUsername(username);
                if (found.isEmpty() || !found.get().matchesPassword(currentPassword)) {
                    registerFailure(key, username, "change-password");
                    throw new AuthException(AuthException.Reason.INVALID_CREDENTIALS, "The current password is incorrect.");
                }
                Account account = found.get();
                validateNewPassword(account, currentPassword, newPassword);

                account.setPasswordHash(PasswordHasher.hash(newPassword));
                accounts.save();
                attempts.remove(key);
                logoutEverywhere(account.getId(), keepSessionToken);
                audit.record(account.getUsername(), "PASSWORD_CHANGED", account.getId(), "other sessions signed out");
            } finally {
                if (currentPassword != null) Arrays.fill(currentPassword, '\0');
                if (newPassword != null) Arrays.fill(newPassword, '\0');
            }
        }

        /** Password rule: 8-64 characters, at least one letter and one digit, not the username, not unchanged. */
        static void validateNewPassword(Account account, char[] current, char[] candidate) {
            String pw = new String(candidate);
            if (pw.length() < 8 || pw.length() > 64) {
                throw new AuthException(AuthException.Reason.WEAK_PASSWORD, "The new password must be 8 to 64 characters long.");
            }
            if (!pw.matches(".*[A-Za-z].*") || !pw.matches(".*[0-9].*")) {
                throw new AuthException(AuthException.Reason.WEAK_PASSWORD, "The new password must contain a letter and a digit.");
            }
            if (pw.equalsIgnoreCase(account.getUsername())) {
                throw new AuthException(AuthException.Reason.WEAK_PASSWORD, "The new password cannot be your username.");
            }
            if (Arrays.equals(current, candidate)) {
                throw new AuthException(AuthException.Reason.WEAK_PASSWORD, "The new password must differ from the current one.");
            }
        }

        private static String newToken() {
            byte[] b = new byte[32];
            RANDOM.nextBytes(b);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        }
    }

    // ============================================================================================
    // 4 of 5: AuthFilter
    // runs before every request: no session -> login page / 401; not staff -> 403
    // ============================================================================================
    /**
     * Server-side role-based access control (SRS F17, 4.2 "Access control").
     *
     * An instance is attached to each {@code HttpContext}. It resolves the caller's session from
     * the {@code CONMOD_SESSION} cookie or an {@code Authorization: Bearer} header, makes it available
     * to the handler for the duration of this request only, and then either lets the request through
     * or answers:
     * <ul>
     *   <li>API routes: 401 JSON when not signed in, 403 JSON when the role is not allowed.</li>
     *   <li>HTML pages: 302 redirect to the login page (protected navigation).</li>
     * </ul>
     *
     * Owner: Engineering Team (U1 Login - protected navigation).
     */
    public static class AuthFilter extends Filter {

        public static final String SESSION_COOKIE = "CONMOD_SESSION";

        /**
         * Session of the request currently being handled on this thread.
         * NOTE: HttpExchange.setAttribute() is NOT used on purpose - in the JDK implementation those
         * attributes live on the shared HttpContext, so they would leak one user's session into
         * another user's request. The JDK runs filters and the handler on the same thread, so a
         * ThreadLocal that is cleared in a finally block is request-scoped.
         */
        private static final ThreadLocal<Session> CURRENT = new ThreadLocal<>();

        /** Who may use a route. */
        public enum Access {
            PUBLIC,
            SIGNED_IN,
            STAFF
        }

        private final AuthService authService;
        private final Access apiAccess;
        private final Map<String, Access> pageRules;
        private final boolean enforce;

        private AuthFilter(AuthService authService, Access apiAccess, Map<String, Access> pageRules, boolean enforce) {
            this.authService = authService;
            this.apiAccess = apiAccess;
            this.pageRules = pageRules;
            this.enforce = enforce;
        }

        /** Filter for a JSON API context. */
        public static AuthFilter forApi(AuthService authService, Access access, boolean enforce) {
            return new AuthFilter(authService, access, null, enforce);
        }

        /** Filter for the static-file context: only the listed page paths are protected. */
        public static AuthFilter forPages(AuthService authService, Map<String, Access> pageRules, boolean enforce) {
            return new AuthFilter(authService, null, pageRules, enforce);
        }

        /** Returns the session of the request being handled (resolved by this filter), if any. */
        public static Optional<Session> session(HttpExchange ex) {
            return Optional.ofNullable(CURRENT.get());
        }

        /** Reads the token from the cookie or the Authorization header. */
        public static String token(HttpExchange ex) {
            String cookie = HttpUtil.cookie(ex, SESSION_COOKIE);
            if (cookie != null && !cookie.isBlank()) return cookie;
            List<String> auth = ex.getRequestHeaders().get("Authorization");
            if (auth != null) {
                for (String h : auth) {
                    if (h != null && h.regionMatches(true, 0, "Bearer ", 0, 7)) return h.substring(7).trim();
                }
            }
            return null;
        }

        @Override
        public void doFilter(HttpExchange ex, Chain chain) throws IOException {
            Optional<Session> session = authService.findSession(token(ex));
            CURRENT.set(session.orElse(null));
            try {
                applyRules(ex, chain, session);
            } finally {
                CURRENT.remove();
            }
        }

        private void applyRules(HttpExchange ex, Chain chain, Optional<Session> session) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                chain.doFilter(ex);
                return;
            }

            boolean page = pageRules != null;
            Access required = page ? pageRules.getOrDefault(normalise(ex.getRequestURI().getPath()), Access.PUBLIC) : apiAccess;

            if (!enforce || required == Access.PUBLIC) {
                chain.doFilter(ex);
                return;
            }

            if (session.isEmpty()) {
                if (page) {
                    HttpUtil.redirect(ex, "/login.html" + (required == Access.STAFF ? "?portal=staff" : ""));
                } else {
                    HttpUtil.sendError(ex, 401, "NOT_AUTHENTICATED", "Please sign in first.");
                }
                return;
            }

            if (required == Access.STAFF && !session.get().getAccount().isStaff()) {
                if (page) {
                    HttpUtil.redirect(ex, "/login.html?portal=staff&denied=1");
                } else {
                    HttpUtil.sendError(ex, 403, "FORBIDDEN", "This action is restricted to Moderators and Admins.");
                }
                return;
            }

            chain.doFilter(ex);
        }

        private static String normalise(String path) {
            if (path == null || path.isEmpty() || "/".equals(path)) return "/index.html";
            return path;
        }

        @Override
        public String description() {
            return "ConMod session and role-based access filter";
        }
    }

    // ============================================================================================
    // 5 of 5: AuthRoutes
    // the /api/auth/login, /logout, /me and /change-password endpoints
    // ============================================================================================
    /**
     * REST endpoints behind the sign-in screens (U1).
     *
     * <pre>
     * POST /api/auth/login            {username, password, role, portal}  -> sets CONMOD_SESSION cookie
     * POST /api/auth/logout                                                -> clears the cookie
     * GET  /api/auth/me                                                    -> current session or 401
     * POST /api/auth/change-password  {username, currentPassword, newPassword}
     * </pre>
     *
     * The {@code /api/auth} context is PUBLIC in the access table; each handler checks what it needs.
     *
     * Owner: Engineering Team (U1 Login).
     */
    public static class AuthRoutes {

        private final AuthService auth;

        public AuthRoutes(AuthService auth) {
            this.auth = auth;
        }

        public void register(HttpServer server, AuthFilter publicFilter) {
            server.createContext("/api/auth/login", new Login()).getFilters().add(publicFilter);
            server.createContext("/api/auth/register", new RegisterRoute()).getFilters().add(publicFilter);
            server.createContext("/api/auth/logout", new Logout()).getFilters().add(publicFilter);
            server.createContext("/api/auth/me", new Me()).getFilters().add(publicFilter);
            server.createContext("/api/auth/change-password", new ChangePassword()).getFilters().add(publicFilter);
            server.createContext("/api/auth/supabase-session", new SupabaseSessionExchange()).getFilters().add(publicFilter);
        }

        private static char[] chars(Map<String, Object> body, String key) {
            Object v = body.get(key);
            return v == null ? null : String.valueOf(v).toCharArray();
        }

        private final class Login extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                Map<String, Object> body = HttpUtil.readJsonObject(ex);
                String username = Json.str(body, "username");
                Role role = Role.parse(Json.str(body, "role"));
                Portal portal = Portal.parse(Json.str(body, "portal"));

                Session s = auth.login(username, chars(body, "password"), role, portal, HttpUtil.clientAddress(ex));

                HttpUtil.setCookie(ex, AuthFilter.SESSION_COOKIE, s.getToken(), AuthService.SESSION_ABSOLUTE_TTL_MS / 1000);
                HttpUtil.sendJson(ex, 200, Json.obj()
                        .put("success", true)
                        .put("session", s)
                        .put("redirect", s.getPortal().getLandingPage())
                        // Returned once so non-browser clients (e.g. the JavaFX moderator app) can use a Bearer header.
                        .put("token", s.getToken())
                        .toJson());
            }
        }

        private final class Logout extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                auth.logout(AuthFilter.token(ex));
                HttpUtil.clearCookie(ex, AuthFilter.SESSION_COOKIE);
                HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).put("redirect", "/login.html").toJson());
            }
        }

        private final class Me extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                Optional<Session> s = AuthFilter.session(ex);
                if (s.isEmpty()) {
                    throw new AuthException(AuthException.Reason.NOT_AUTHENTICATED, "Please sign in first.");
                }
                HttpUtil.sendJson(ex, 200, Json.obj().put("success", true).put("session", s.get()).toJson());
            }
        }

        private final class ChangePassword extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                Map<String, Object> body = HttpUtil.readJsonObject(ex);
                Optional<Session> s = AuthFilter.session(ex);
                // Signed-in users change their own password; from the login screen the username is typed.
                String username = s.map(x -> x.getAccount().getUsername()).orElse(Json.str(body, "username"));
                auth.changePassword(username, chars(body, "currentPassword"), chars(body, "newPassword"),
                        s.map(Session::getToken).orElse(null));
                HttpUtil.sendJson(ex, 200, Json.obj().put("success", true)
                        .put("message", "Password changed. Other sessions were signed out.").toJson());
            }
        }

        private final class SupabaseSessionExchange extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                Map<String, Object> body = HttpUtil.readJsonObject(ex);
                String accessToken = Json.str(body, "access_token");
                if (accessToken == null || accessToken.isBlank()) {
                    throw new AuthException(AuthException.Reason.BAD_REQUEST, "Missing access_token from Supabase.");
                }
                String username = Json.str(body, "username");
                String email = Json.str(body, "email");
                String userId = Json.str(body, "user_id");
                Role role = Role.parse(Json.str(body, "role"));
                Portal portal = Portal.parse(Json.str(body, "portal"));

                Session s = auth.loginWithSupabase(userId, username, email, role, portal, HttpUtil.clientAddress(ex));

                HttpUtil.setCookie(ex, AuthFilter.SESSION_COOKIE, s.getToken(), AuthService.SESSION_ABSOLUTE_TTL_MS / 1000);
                HttpUtil.sendJson(ex, 200, Json.obj()
                        .put("success", true)
                        .put("session", s)
                        .put("redirect", s.getPortal().getLandingPage())
                        .put("token", s.getToken())
                        .toJson());
            }
        }

        private final class RegisterRoute extends JsonRoute {
            @Override
            protected void handleJson(HttpExchange ex) throws IOException {
                HttpUtil.requireMethod(ex, "POST");
                Map<String, Object> body = HttpUtil.readJsonObject(ex);
                String username = Json.str(body, "username");
                String email = Json.str(body, "email");
                String displayName = Json.str(body, "displayName");
                Role role = Role.parse(Json.str(body, "role"));
                Portal portal = Portal.parse(Json.str(body, "portal"));

                Session s = auth.register(username, email, displayName, chars(body, "password"),
                        role == null ? Role.USER : role, portal == null ? Portal.CHAT : portal,
                        HttpUtil.clientAddress(ex));

                HttpUtil.setCookie(ex, AuthFilter.SESSION_COOKIE, s.getToken(), AuthService.SESSION_ABSOLUTE_TTL_MS / 1000);
                HttpUtil.sendJson(ex, 201, Json.obj()
                        .put("success", true)
                        .put("session", s)
                        .put("redirect", s.getPortal().getLandingPage())
                        .put("token", s.getToken())
                        .toJson());
            }
        }
    }
}
