package com.conmod.discord.auth;

import com.conmod.discord.auth.LoginSystem.*;
import com.conmod.discord.util.WebHelpers.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/*
 * READ ME FIRST - UserAccounts.java
 * ------------------------------------------------------------
 * Who can sign in to Discord, and with which role.
 *
 * Defines the three roles, the two portals (Discord chat and the staff Moderation Dashboard),
 * how passwords are hashed, what an account is, and where accounts are saved.
 *
 * SRS: U1 Login (SRS F1, F17, 4.2)
 *
 * Classes in this file, in reading order (each is a normal class, nested to keep the file count low):
 *   1. Role                       USER, MODERATOR or ADMIN; isStaff() says who may open the Moderation Dashboard
 *   2. Portal                     DISCORD (the chat, any role) or STAFF (Moderators and Admins only)
 *   3. PasswordHasher             turns a password into a salted PBKDF2 hash and checks it later
 *   4. Account                    one person who can sign in; the password hash never leaves this class
 *   5. AccountRepository          loads/saves accounts in discord_platform/data/accounts.tsv; creates demo accounts
 *
 * How it connects: LoginSystem.AuthService uses AccountRepository to check usernames and passwords.
 *
 * Owner: Krishna Naduviledath Shijil (Group 7).
 */
public final class UserAccounts {

    private UserAccounts() {
        // Only a container for the classes below; never instantiated.
    }

    // ============================================================================================
    // 1 of 5: Role
    // USER, MODERATOR or ADMIN; isStaff() says who may open the Moderation Dashboard
    // ============================================================================================
    /**
     * Roles from SRS F1 / F17. Ordinary users may only use the Discord platform;
     * Moderators and Admins may also open the staff-only Moderation Dashboard.
     *
     * Owner: Krishna Naduviledath Shijil (U1 Login).
     */
    public static enum Role {
        USER("User", false),
        MODERATOR("Moderator", true),
        ADMIN("Admin", true);

        private final String label;
        private final boolean staff;

        Role(String label, boolean staff) {
            this.label = label;
            this.staff = staff;
        }

        public String getLabel() {
            return label;
        }

        /** True for roles allowed into the Moderation Dashboard / staff APIs. */
        public boolean isStaff() {
            return staff;
        }

        /** Lenient parser accepting "user", "Moderator", "ADMIN" etc. Returns null when unknown. */
        public static Role parse(String value) {
            if (value == null) return null;
            for (Role r : values()) {
                if (r.name().equalsIgnoreCase(value.trim()) || r.label.equalsIgnoreCase(value.trim())) {
                    return r;
                }
            }
            return null;
        }
    }

    // ============================================================================================
    // 2 of 5: Portal
    // DISCORD (the chat, any role) or STAFF (Moderators and Admins only)
    // ============================================================================================
    /**
     * The two front doors described in SRS section 3.3 "Portal Separation".
     *
     * Owner: Krishna Naduviledath Shijil (U1 Login).
     */
    public static enum Portal {
        /** The Discord chat: channels, send, report, status, appeals. Any signed-in role. */
        DISCORD("/index.html"),
        /** Staff-only Moderation Dashboard. Moderator and Admin only. */
        STAFF("/staff.html");

        private final String landingPage;

        Portal(String landingPage) {
            this.landingPage = landingPage;
        }

        public String getLandingPage() {
            return landingPage;
        }

        public boolean admits(Role role) {
            return this == DISCORD || (role != null && role.isStaff());
        }

        public static Portal parse(String value) {
            if (value == null) return DISCORD;
            return "staff".equalsIgnoreCase(value.trim()) ? STAFF : DISCORD;
        }
    }

    // ============================================================================================
    // 3 of 5: PasswordHasher
    // turns a password into a salted PBKDF2 hash and checks it later
    // ============================================================================================
    /**
     * Salted PBKDF2 password hashing using only the JDK (SRS 4.2: "Passwords are stored as hashes").
     *
     * Stored format: {@code pbkdf2$<iterations>$<base64 salt>$<base64 hash>} so the work factor
     * can be raised later without breaking existing accounts.
     *
     * Owner: Krishna Naduviledath Shijil (U1 Login).
     */
    public static final class PasswordHasher {

        private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
        private static final int ITERATIONS = 120_000;
        private static final int SALT_BYTES = 16;
        private static final int KEY_BITS = 256;
        private static final SecureRandom RANDOM = new SecureRandom();

        private PasswordHasher() {}

        public static String hash(char[] password) {
            byte[] salt = new byte[SALT_BYTES];
            RANDOM.nextBytes(salt);
            byte[] dk = derive(password, salt, ITERATIONS);
            Base64.Encoder b64 = Base64.getEncoder();
            return "pbkdf2$" + ITERATIONS + "$" + b64.encodeToString(salt) + "$" + b64.encodeToString(dk);
        }

        /** Constant-time verification of a password against a stored hash string. */
        public static boolean verify(char[] password, String stored) {
            if (password == null || stored == null) return false;
            String[] parts = stored.split("\\$");
            if (parts.length != 4 || !"pbkdf2".equals(parts[0])) return false;
            try {
                int iterations = Integer.parseInt(parts[1]);
                byte[] salt = Base64.getDecoder().decode(parts[2]);
                byte[] expected = Base64.getDecoder().decode(parts[3]);
                byte[] actual = derive(password, salt, iterations);
                return MessageDigest.isEqual(expected, actual);
            } catch (IllegalArgumentException e) {
                return false;
            }
        }

        private static byte[] derive(char[] password, byte[] salt, int iterations) {
            PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_BITS);
            try {
                return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("PBKDF2 is not available in this JDK", e);
            } finally {
                spec.clearPassword();
            }
        }
    }

    // ============================================================================================
    // 4 of 5: Account
    // one person who can sign in; the password hash never leaves this class
    // ============================================================================================
    /**
     * A sign-in account. The password hash is encapsulated: it never leaves this class
     * except through {@link #matchesPassword(char[])} and the repository's storage format.
     *
     * Owner: Krishna Naduviledath Shijil (U1 Login). Account administration (U12) is Ishan's;
     * he can use the setters below from his Admin screens.
     */
    public static class Account implements Json.Jsonable {

        private final String id;
        private final String username;
        private String displayName;
        private Role role;
        private String passwordHash;
        private boolean active;
        private String avatarColor;

        public Account(String id, String username, String displayName, Role role,
                       String passwordHash, boolean active, String avatarColor) {
            if (id == null || username == null || role == null || passwordHash == null) {
                throw new IllegalArgumentException("Account id, username, role and hash are required");
            }
            this.id = id;
            this.username = username;
            this.displayName = displayName == null || displayName.isBlank() ? username : displayName;
            this.role = role;
            this.passwordHash = passwordHash;
            this.active = active;
            this.avatarColor = avatarColor == null || avatarColor.isBlank() ? "#5865F2" : avatarColor;
        }

        public String getId() { return id; }
        public String getUsername() { return username; }
        public String getDisplayName() { return displayName; }
        public Role getRole() { return role; }
        public boolean isActive() { return active; }
        public String getAvatarColor() { return avatarColor; }
        public boolean isStaff() { return role.isStaff(); }

        public synchronized boolean matchesPassword(char[] candidate) {
            return PasswordHasher.verify(candidate, passwordHash);
        }

        synchronized void setPasswordHash(String newHash) { this.passwordHash = newHash; }
        synchronized String getPasswordHash() { return passwordHash; }

        public synchronized void setRole(Role role) { if (role != null) this.role = role; }
        public synchronized void setActive(boolean active) { this.active = active; }
        public synchronized void setDisplayName(String name) { if (name != null && !name.isBlank()) this.displayName = name.trim(); }
        public synchronized void setAvatarColor(String color) {
            if (color != null && color.matches("#[0-9a-fA-F]{6}")) this.avatarColor = color;
        }

        /** Public view: never includes the password hash. */
        @Override
        public String toJson() {
            return Json.obj()
                    .put("id", id)
                    .put("username", username)
                    .put("displayName", displayName)
                    .put("role", role.name())
                    .put("roleLabel", role.getLabel())
                    .put("isStaff", role.isStaff())
                    .put("active", active)
                    .put("avatarColor", avatarColor)
                    .toJson();
        }
    }

    // ============================================================================================
    // 5 of 5: AccountRepository
    // loads/saves accounts in discord_platform/data/accounts.tsv; creates demo accounts
    // ============================================================================================
    /**
     * File-backed store of accounts (SRS 2.3: "uses a local database or files for storage").
     *
     * Format: one account per line in {@code discord_platform/data/accounts.tsv}
     * {@code id \t username \t displayName \t ROLE \t active \t avatarColor \t passwordHash}.
     * Writes go to a temp file first and are then moved into place so a crash never leaves
     * a half-written file.
     *
     * On first start, when the file does not exist, demo accounts are seeded so the
     * team can sign in immediately (see {@link #seedDemoAccounts()}).
     *
     * Owner: Krishna Naduviledath Shijil (U1 Login).
     */
    public static final class AccountRepository {

        private final Path file;
        private final Map<String, Account> byUsername = new ConcurrentHashMap<>();
        private final Map<String, Account> byId = new ConcurrentHashMap<>();

        /** @param file storage file; pass null for an in-memory repository (unit tests). */
        public AccountRepository(Path file) {
            this.file = file;
            load();
            if (byUsername.isEmpty()) {
                seedDemoAccounts();
            }
        }

        private static String key(String username) {
            return username == null ? "" : username.trim().toLowerCase();
        }

        public Optional<Account> findByUsername(String username) {
            return Optional.ofNullable(byUsername.get(key(username)));
        }

        public Optional<Account> findById(String id) {
            return Optional.ofNullable(id == null ? null : byId.get(id));
        }

        public Collection<Account> findAll() {
            return new ArrayList<>(byId.values());
        }

        /** Creates a new account. Used by the seeder and by Admin account management (U12). */
        public synchronized Account create(String username, String displayName, Role role, char[] password, String avatarColor) {
            if (username == null || !username.trim().matches("[A-Za-z0-9_.-]{3,32}")) {
                throw new IllegalArgumentException("Username must be 3-32 characters: letters, digits, _ . -");
            }
            if (byUsername.containsKey(key(username))) {
                throw new IllegalArgumentException("Username already exists: " + username);
            }
            String id = "acc-" + key(username).replaceAll("[^a-z0-9]", "");
            Account acc = new Account(id, username.trim(), displayName, role, PasswordHasher.hash(password), true, avatarColor);
            byUsername.put(key(username), acc);
            byId.put(id, acc);
            save();
            return acc;
        }

        /** Persists the current state of every account (call after any change). */
        public synchronized void save() {
            if (file == null) return;
            List<String> lines = new ArrayList<>();
            lines.add("# ConMod accounts - managed by the application. Do not commit this file.");
            for (Account a : byId.values()) {
                lines.add(String.join("\t",
                        a.getId(), a.getUsername(), clean(a.getDisplayName()), a.getRole().name(),
                        Boolean.toString(a.isActive()), a.getAvatarColor(), a.getPasswordHash()));
            }
            try {
                Files.createDirectories(file.getParent());
                Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
                Files.write(tmp, lines, StandardCharsets.UTF_8);
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                System.err.println("[AccountRepository] Failed to save accounts: " + e.getMessage());
            }
        }

        private static String clean(String s) {
            return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
        }

        private void load() {
            if (file == null || !Files.exists(file)) return;
            try {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    if (line.isBlank() || line.startsWith("#")) continue;
                    String[] p = line.split("\t", -1);
                    if (p.length < 7) continue;
                    Role role = Role.parse(p[3]);
                    if (role == null) continue;
                    Account a = new Account(p[0], p[1], p[2], role, p[6], Boolean.parseBoolean(p[4]), p[5]);
                    byUsername.put(key(a.getUsername()), a);
                    byId.put(a.getId(), a);
                }
            } catch (IOException e) {
                System.err.println("[AccountRepository] Failed to load accounts: " + e.getMessage());
            }
        }

        /**
         * Demo accounts for the lab demonstration. Change these passwords after the first sign-in
         * (Change Password on the login screen), or delete data/accounts.tsv to reseed.
         */
        private void seedDemoAccounts() {
            create("alice", "Alice", Role.USER, "Alice#2026".toCharArray(), "#EB459E");
            create("bob", "Bob", Role.USER, "Bob#2026x".toCharArray(), "#FEE75C");
            create("mod_alex", "Alex_Mod", Role.MODERATOR, "Mod#2026x".toCharArray(), "#57F287");
            create("mod_sam", "Sam_Mod", Role.MODERATOR, "Mod#2026y".toCharArray(), "#9B59B6");
            create("admin", "Admin", Role.ADMIN, "Admin#2026".toCharArray(), "#ED4245");
            System.out.println("[AccountRepository] Seeded demo accounts: alice, bob (User), mod_alex, mod_sam (Moderator), admin (Admin)");
        }
    }
}
