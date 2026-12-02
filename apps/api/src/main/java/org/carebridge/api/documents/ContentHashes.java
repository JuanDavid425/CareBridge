package org.carebridge.api.documents;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Lower-case hex SHA-256, the form stored in the database and used as storage key. */
public final class ContentHashes {

    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    private ContentHashes() {
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    public static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    public static boolean isSha256(String value) {
        return value != null && SHA256_HEX.matcher(value).matches();
    }
}
