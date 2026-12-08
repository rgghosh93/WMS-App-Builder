package com.wms.marketplace.admins;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.wms.marketplace.web.ApiException;

/** The marketplace's administrators: making the first one, signing in and out, and adding and removing others. */
@Service
public class Admins {

    private static final Logger log = LoggerFactory.getLogger(Admins.class);
    static final Duration SESSION = Duration.ofHours(12);
    static final int MOST_FAILURES = 5;
    static final Duration LOCKOUT = Duration.ofMinutes(5);
    /** A setup key short enough to guess opens nothing. */
    static final int MIN_KEY = 20;

    /** An administrator as shown. */
    public record View(UUID id, String userId, String name, Instant createdAt, String createdBy) {
    }

    private final AdminRepository admins;
    private final AdminSessionRepository sessions;
    private final byte[] setupKey;
    private final SecureRandom random = new SecureRandom();
    /** Checked when there is no such user, so that takes as long as a wrong password. */
    private final String decoy = Passwords.hash("decoy-password-x");

    Admins(AdminRepository admins, AdminSessionRepository sessions, @Value("${marketplace.setup.key:}") String setupKey) {
        this.admins = admins;
        this.sessions = sessions;
        String key = setupKey == null ? "" : setupKey.trim();
        if (!key.isEmpty() && key.length() < MIN_KEY) {
            log.warn("marketplace.setup.key is shorter than {} characters, so it is not used", MIN_KEY);
            key = "";
        }
        this.setupKey = key.getBytes(StandardCharsets.UTF_8);
    }

    @Transactional(readOnly = true)
    public boolean setupNeeded() {
        return admins.count() == 0;
    }

    /** Makes the first administrator, while there is none: here without a key, or with the setup key. */
    @Transactional
    public View setUp(String userId, String name, String password, String key, boolean here) {
        if (!setupNeeded()) {
            throw ApiException.conflict("The marketplace is set up already. Sign in instead.");
        }
        boolean keyOpens = setupKey.length > 0 && key != null && MessageDigest.isEqual(setupKey, key.trim().getBytes(StandardCharsets.UTF_8));
        if (!here && !keyOpens) {
            throw new ApiException(HttpStatus.FORBIDDEN, setupKey.length == 0
                    ? "Set MARKETPLACE_SETUP_KEY on the server to make the first administrator"
                    : "That isn't the setup key", Map.of("setupKey", "isn't the setup key"));
        }
        return add(userId, name, password, null);
    }

    @Transactional
    public View add(String userId, String name, String password, String by) {
        String id = userId.strip().toUpperCase(Locale.ROOT);
        if (!id.matches("[A-Z0-9._-]{2,40}")) {
            throw ApiException.invalid("That user ID can't be used", Map.of("userId", "use 2 to 40 letters, digits, dots, dashes or underscores"));
        }
        if (admins.findByUserIdIgnoreCase(id).isPresent()) {
            throw ApiException.invalid("That user ID is taken", Map.of("userId", "is taken"));
        }
        Passwords.check(password, id, "password");
        return view(admins.save(new Admin(id, name.strip(), Passwords.hash(password), by, Instant.now())));
    }

    @Transactional(readOnly = true)
    public List<View> list() {
        return admins.findAllByOrderByNameAsc().stream().map(Admins::view).toList();
    }

    @Transactional
    public void remove(UUID id, SignedIn by) {
        if (id.equals(by.id())) {
            throw ApiException.conflict("You can't remove yourself. Ask another administrator.");
        }
        Admin admin = admins.findById(id).orElseThrow(() -> ApiException.notFound("There is no such administrator"));
        sessions.deleteByAdmin(admin.getId());
        admins.delete(admin);
    }

    /** A new session token, if the password is right. Wrong ones are counted, and too many lock the user out for a while. */
    @Transactional(noRollbackFor = ApiException.class)
    public String signIn(String userId, String password) {
        Instant now = Instant.now();
        Optional<Admin> found = admins.findByUserIdIgnoreCase(userId == null ? "" : userId.strip());
        if (found.isEmpty()) {
            Passwords.matches(password, decoy);
            throw wrong();
        }
        Admin admin = found.get();
        if (admin.getLockedUntil() != null && admin.getLockedUntil().isAfter(now)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many wrong passwords. Try again in a few minutes.");
        }
        if (!Passwords.matches(password, admin.getPasswordHash())) {
            admin.failed(MOST_FAILURES, LOCKOUT, now);
            throw wrong();
        }
        admin.succeeded();
        sessions.deleteExpired(now);
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.save(new AdminSession(sha256(token), admin.getId(), now, now.plus(SESSION)));
        return token;
    }

    @Transactional(readOnly = true)
    public Optional<SignedIn> find(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return sessions.findById(sha256(token)).filter(s -> s.getExpiresAt().isAfter(Instant.now()))
                .flatMap(s -> admins.findById(s.getAdminId())).map(a -> new SignedIn(a.getId(), a.getUserId(), a.getName()));
    }

    @Transactional
    public void signOut(String token) {
        if (token != null && !token.isBlank()) {
            sessions.deleteById(sha256(token));
        }
    }

    @Transactional
    public void changePassword(SignedIn who, String current, String chosen) {
        Admin admin = admins.findById(who.id()).orElseThrow(() -> ApiException.notFound("There is no such administrator"));
        if (!Passwords.matches(current, admin.getPasswordHash())) {
            throw ApiException.invalid("That isn't your password", Map.of("current", "isn't your password"));
        }
        Passwords.check(chosen, admin.getUserId(), "password");
        admin.setPasswordHash(Passwords.hash(chosen));
    }

    private static ApiException wrong() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "That user ID and password don't match");
    }

    private static View view(Admin a) {
        return new View(a.getId(), a.getUserId(), a.getName(), a.getCreatedAt(), a.getCreatedBy());
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
