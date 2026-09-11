package com.alodra.util;

/**
 * Normalizes phone input to a single canonical E.164-style form so "9876543210",
 * "+91 98765 43210", and "091-9876543210" all resolve to the same DB row / Redis key.
 * Deliberately simple (not a full libphonenumber integration) — matches the scope of
 * the rest of this codebase's dependency footprint. India-first (+91), since that's
 * this deployment's market, but structured so another country code prefix could be
 * added without changing callers.
 */
public final class PhoneNormalizer {

    private PhoneNormalizer() {
    }

    /**
     * @return the normalized form (e.g. "+919876543210"), or null if the input doesn't
     *         look like a plausible phone number at all. Callers must treat null as a
     *         validation failure, not silently proceed.
     */
    public static String normalize(String rawPhone) {
        if (rawPhone == null) {
            return null;
        }
        String digitsAndPlus = rawPhone.trim().replaceAll("[^+0-9]", "");
        if (digitsAndPlus.isEmpty()) {
            return null;
        }

        String digitsOnly = digitsAndPlus.replace("+", "");

        // Already has a country code.
        if (digitsAndPlus.startsWith("+")) {
            return digitsOnly.length() >= 8 && digitsOnly.length() <= 15 ? "+" + digitsOnly : null;
        }

        // Bare 10-digit Indian mobile number — the common case for this deployment.
        if (digitsOnly.length() == 10) {
            return "+91" + digitsOnly;
        }

        // 91-prefixed without a leading +.
        if (digitsOnly.length() == 12 && digitsOnly.startsWith("91")) {
            return "+" + digitsOnly;
        }

        // Anything else we can't confidently normalize — reject rather than guess.
        return null;
    }
}
