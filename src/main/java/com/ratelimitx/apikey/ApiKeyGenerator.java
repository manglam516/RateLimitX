package com.ratelimitx.apikey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

@Component
class ApiKeyGenerator {
    private static final String PREFIX = "rlx_";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Pattern FORMAT = Pattern.compile("rlx_[A-Za-z0-9_-]{43}");
    private final SecureRandom random = new SecureRandom();

    String generate() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return PREFIX + ENCODER.encodeToString(bytes);
    }

    static String displayPrefix(String key) {
        return key.substring(0, PREFIX.length() + 8);
    }

    static boolean validFormat(String key) {
        if (key == null || key.length() != 47 || !FORMAT.matcher(key).matches()) {
            return false;
        }
        // Reject aliases with nonzero unused bits in the last Base64 character.
        String value = key.substring(PREFIX.length());
        return ENCODER.encodeToString(Base64.getUrlDecoder().decode(value)).equals(value);
    }

    static String digest(String key) {
        try {
            var sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }
}
