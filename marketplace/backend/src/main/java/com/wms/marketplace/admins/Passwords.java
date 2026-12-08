package com.wms.marketplace.admins;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import com.wms.marketplace.web.ApiException;

/** Which passwords may be used, and how they are kept: salted PBKDF2, as {@code pbkdf2$iterations$salt$hash}. */
final class Passwords {

    static final int MIN = 12;
    static final int MAX = 128;
    private static final int ITERATIONS = 600_000;
    private static final Set<String> COMMON = Set.of("password", "passw0rd", "administrator", "marketplace", "welcome",
            "letmein", "qwerty", "qwertyuiop", "1234567890", "0123456789", "changeme", "iloveyou");
    private static final SecureRandom RANDOM = new SecureRandom();

    private Passwords() {
    }

    static void check(String password, String userId, String field) {
        String problem = problemWith(password, userId);
        if (problem != null) {
            throw ApiException.invalid("That password can't be used", Map.of(field, problem));
        }
    }

    private static String problemWith(String password, String userId) {
        if (password == null || password.length() < MIN) {
            return "use at least " + MIN + " characters";
        }
        if (password.length() > MAX) {
            return "use at most " + MAX + " characters";
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (userId != null && !userId.isBlank() && lower.contains(userId.toLowerCase(Locale.ROOT))) {
            return "don't use the user ID in it";
        }
        String bare = lower.replaceAll("^[^a-z]+|[^a-z]+$", "");
        if (password.chars().distinct().count() < 5 || COMMON.contains(bare) || COMMON.contains(lower)) {
            return "too easy to guess";
        }
        return null;
    }

    static String hash(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        Base64.Encoder base64 = Base64.getEncoder();
        return "pbkdf2$" + ITERATIONS + "$" + base64.encodeToString(salt) + "$" + base64.encodeToString(derive(password, salt, ITERATIONS));
    }

    static boolean matches(String password, String stored) {
        String[] parts = stored.split("\\$");
        if (password == null || parts.length != 4 || !parts[0].equals("pbkdf2")) {
            return false;
        }
        byte[] salt = Base64.getDecoder().decode(parts[2]);
        byte[] expected = Base64.getDecoder().decode(parts[3]);
        return MessageDigest.isEqual(expected, derive(password, salt, Integer.parseInt(parts[1])));
    }

    private static byte[] derive(String password, byte[] salt, int iterations) {
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(new PBEKeySpec(password.toCharArray(), salt, iterations, 256)).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 is not available", e);
        }
    }
}
