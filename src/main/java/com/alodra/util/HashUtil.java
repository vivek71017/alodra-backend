package com.alodra.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import com.alodra.service.AuthService;
import com.alodra.service.PhoneOtpService;

/**
 * Extracted from AuthService's existing private sha256Hex method (used for OTP hashes,
 * reset-token hashes, refresh-token hashes) so PhoneOtpService can hash phone OTPs the
 * same way without duplicating the algorithm. AuthService's own method now just
 * delegates here — same behavior, same output, nothing about the existing email/reset/
 * refresh-token flows changes.
 */
public final class HashUtil {

    private HashUtil() {
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e); // never happens on a standard JVM
        }
    }
}
