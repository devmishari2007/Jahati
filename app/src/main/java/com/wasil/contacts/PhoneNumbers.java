package com.wasil.contacts;

/**
 * Pure phone-number normalization and canonical-key logic (JVM-testable).
 *
 * Canonical key rules:
 *  - "+X" and "00X" always unify to X.
 *  - With a default country code set (e.g. "966"), a local "0..." number
 *    becomes code + rest, a bare subscriber number becomes code + number,
 *    and a bare "code..." number stays as-is, so all four forms unify.
 *  - Without a default code, local and international forms stay distinct;
 *    the country is never guessed.
 * Arabic-Indic and Persian digits are normalized to Latin digits everywhere.
 */
public final class PhoneNumbers {
    private PhoneNumbers() {}

    /** Extracts digits (any script) as Latin digits, dropping everything else. */
    public static String asciiDigits(String input) {
        if (input == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            int digit = Character.digit(input.charAt(i), 10);
            if (digit >= 0) out.append((char) ('0' + digit));
        }
        return out.toString();
    }

    /** Converts non-Latin digits inside arbitrary text (e.g. a search query). */
    public static String normalizeDigitsInText(String input) {
        if (input == null) return "";
        StringBuilder out = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            int digit = Character.digit(c, 10);
            out.append(digit >= 0 ? (char) ('0' + digit) : c);
        }
        return out.toString();
    }

    /** Keeps an optional leading plus for display while normalizing digits. */
    public static String display(String input) {
        if (input == null) return "";
        String normalized = input.trim();
        boolean plus = normalized.startsWith("+");
        String digits = asciiDigits(normalized);
        if (!plus && normalized.startsWith("00") && digits.length() > 2) {
            return "+" + digits.substring(2);
        }
        return (plus ? "+" : "") + digits;
    }

    /** Normalizes a user-entered default country code; "" when unset/invalid. */
    public static String normalizeCode(String input) {
        String digits = asciiDigits(input == null ? "" : input.trim());
        if (digits.startsWith("00")) digits = digits.substring(2);
        if (digits.isEmpty() || digits.length() > 3 || digits.charAt(0) == '0') return "";
        return digits;
    }

    public static boolean isValidCode(String input) {
        if (input == null || input.trim().isEmpty()) return true; // empty = unset, allowed
        return !normalizeCode(input).isEmpty();
    }

    /** Canonical comparison key with no default country code. */
    public static String key(String input) {
        return canonicalKey(input, "");
    }

    /** Canonical comparison key honoring an optional default country code. */
    public static String canonicalKey(String input, String defaultCode) {
        if (input == null) return "";
        String trimmed = input.trim();
        String digits = asciiDigits(trimmed);
        if (digits.isEmpty()) return "";
        boolean international = trimmed.startsWith("+");
        if (digits.startsWith("00") && digits.length() > 2) {
            digits = digits.substring(2);
            international = true;
        }
        if (international) return digits;
        String code = normalizeCode(defaultCode);
        if (code.isEmpty()) return digits;
        if (digits.startsWith("0")) {
            return code + digits.substring(1);
        }
        if (digits.startsWith(code) && digits.length() >= code.length() + 7) {
            return digits; // already bare international form
        }
        return code + digits;
    }

    /**
     * International digits (no plus) when they can be known for certain:
     * explicit +/00 form, or a local number plus a default country code.
     * Returns "" when unknown, so callers can explain instead of guessing.
     */
    public static String internationalDigits(String input, String defaultCode) {
        if (input == null) return "";
        String trimmed = input.trim();
        String digits = asciiDigits(trimmed);
        if (trimmed.startsWith("+")) {
            if (digits.startsWith("00") && digits.length() > 2) digits = digits.substring(2);
            return digits;
        }
        if (digits.startsWith("00") && digits.length() > 2) return digits.substring(2);
        String code = normalizeCode(defaultCode);
        if (code.isEmpty()) return "";
        return canonicalKey(input, code);
    }

    public static boolean isValid(String input) {
        return isValid(input, "");
    }

    public static boolean isValid(String input, String defaultCode) {
        String digits = asciiDigits(input == null ? "" : input);
        if (digits.length() < 7 || digits.length() > 15) return false;
        String key = canonicalKey(input, defaultCode);
        if (key.length() < 7 || key.length() > 15) return false;
        // A leading zero is fine locally (05...), never in international form.
        String trimmed = input.trim();
        boolean international = trimmed.startsWith("+") || digits.startsWith("00");
        return !international || !key.startsWith("0");
    }

    /** Escapes LIKE wildcards for use with ESCAPE '\'. */
    public static String escapeLike(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
