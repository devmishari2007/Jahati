package com.wasil.contacts;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure recovery-import logic (JVM-testable): WhatsApp exported-chat parsing,
 * VCF parsing, and paste-text number extraction.
 *
 * Recovery only ever works on files/text the user exports, shares, or pastes
 * himself. Nothing here reads another app's screen or data.
 *
 * Chat parsing takes the SENDER field only: numbers mentioned inside a
 * message body never become contacts. Senders saved under a name (no number
 * in the export) are counted separately as name-only and are not turned into
 * number-less contacts.
 */
public final class RecoveryImport {
    private RecoveryImport() {}

    /** Outcome of one recovery parse, ready for the preview screen. */
    public static final class Result {
        /** Deduplicated number candidates (name may be empty). */
        public final List<CsvCodec.ImportRow> candidates = new ArrayList<>();
        /** Distinct saved-name senders with no number in the source. */
        public final List<String> nameOnly = new ArrayList<>();
        /** System/preamble/rejected lines that produced nothing. */
        public int ignoredLines;
        /** Extra occurrences of numbers already seen in the same source. */
        public int duplicateInFile;
    }

    // ------------------------------------------------------- WhatsApp export

    // Android: 22/12/26, 6:20 PM - Sender: message   (also 24h, ص/م, dots)
    private static final Pattern ANDROID_HEADER = Pattern.compile(
            "^\\d{1,2}[/.\\-]\\d{1,2}[/.\\-]\\d{2,4}[,،]?\\s+"
                    + "\\d{1,2}:\\d{2}(?::\\d{2})?\\s*"
                    + "(?:[AaPp]\\.?[Mm]\\.?|ص|م|صباحاً|صباحا|مساءً|مساءا)?"
                    + "\\s*[-–—]\\s+(.*)$");
    // iOS: [22/12/2026, 6:20:00 PM] Sender: message
    private static final Pattern IOS_HEADER = Pattern.compile(
            "^\\[\\d{1,2}[/.\\-]\\d{1,2}[/.\\-]\\d{2,4}[,،]?\\s+"
                    + "\\d{1,2}:\\d{2}(?::\\d{2})?\\s*"
                    + "(?:[AaPp]\\.?[Mm]\\.?|ص|م|صباحاً|صباحا|مساءً|مساءا)?"
                    + "\\]\\s*(.*)$");

    private static final String[] SYSTEM_MARKERS = {
            "end-to-end encrypted", "مشفرة تماماً", "مشفرة تماما", "التشفير التام",
            "created group", "created this group", "أنشأ المجموعة", "أنشأت المجموعة",
            "changed the subject", "غيّر موضوع", "غير موضوع", "غيّرت موضوع",
            "changed this group's icon", "غيّر أيقونة", "غير أيقونة",
            "changed the group description", "غيّر وصف المجموعة",
            "security code changed", "تغيّر رمز الأمان", "تغير رمز الأمان",
            "messages are end-to-end", "الرسائل مشفرة",
            "turned on disappearing", "turned off disappearing",
            "فعّل الرسائل ذاتية الاختفاء", "أوقف الرسائل ذاتية الاختفاء",
            "pinned a message", "ثبّت رسالة", "ثبت رسالة"
    };

    private static final Pattern PHONE_LIKE = Pattern.compile(
            "\\+?[\\d\\u0660-\\u0669\\u06F0-\\u06F9]"
                    + "[\\d\\u0660-\\u0669\\u06F0-\\u06F9 \\-()]{5,}"
                    + "[\\d\\u0660-\\u0669\\u06F0-\\u06F9]");

    /**
     * Parses a WhatsApp exported chat (.txt content). Only sender fields are
     * read; message bodies are never scanned for numbers. A system line that
     * unambiguously names a joining/added number is captured; other system
     * lines are counted as ignored.
     */
    public static Result parseWhatsAppChat(String text, String defaultCode) {
        Result result = new Result();
        if (text == null || text.isEmpty()) return result;
        Map<String, CsvCodec.ImportRow> byKey = new LinkedHashMap<>();
        Set<String> names = new LinkedHashSet<>();
        boolean inMessage = false;

        for (String rawLine : normalize(text).split("\n", -1)) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            String rest = headerRest(line);
            if (rest == null) {
                if (!inMessage) result.ignoredLines++; // preamble
                continue; // otherwise a multiline message body: never scanned
            }
            inMessage = true;
            if (isSystemLine(rest)) {
                result.ignoredLines++;
                continue;
            }
            int colon = rest.indexOf(": ");
            if (colon < 0) {
                // No sender field: system line. Capture only an unambiguous
                // joined/added number, e.g. "+967 700 000 001 joined ..." or
                // "Ahmed added +967 700 000 001".
                String joined = joinedNumber(rest);
                if (joined != null) {
                    addCandidate(result, byKey, "", joined, defaultCode);
                } else {
                    result.ignoredLines++;
                }
                continue;
            }
            String sender = rest.substring(0, colon).trim();
            if (sender.startsWith("~")) sender = sender.substring(1).trim();
            if (sender.isEmpty() || sender.length() > 80) {
                result.ignoredLines++;
                continue;
            }
            if (isPhoneSender(sender)) {
                addCandidate(result, byKey, "", sender, defaultCode);
                continue;
            }
            // "Name +967 700 000 001" form, when present.
            Matcher tail = Pattern.compile(
                    "^(.+?)\\s+(\\+[\\d\\u0660-\\u0669\\u06F0-\\u06F9 \\-()]{7,})$")
                    .matcher(sender);
            if (tail.matches() && PhoneNumbers.isValid(tail.group(2), defaultCode)) {
                addCandidate(result, byKey, tail.group(1).trim(),
                        tail.group(2).trim(), defaultCode);
                continue;
            }
            if (!sender.equalsIgnoreCase("You") && !sender.equals("أنت")) {
                names.add(sender);
            }
        }
        result.candidates.addAll(byKey.values());
        result.nameOnly.addAll(names);
        return result;
    }

    private static String headerRest(String line) {
        Matcher android = ANDROID_HEADER.matcher(line);
        if (android.matches()) return android.group(1).trim();
        Matcher ios = IOS_HEADER.matcher(line);
        if (ios.matches()) return ios.group(1).trim();
        return null;
    }

    private static boolean isSystemLine(String rest) {
        String lower = rest.toLowerCase(Locale.ROOT);
        for (String marker : SYSTEM_MARKERS) {
            if (lower.contains(marker.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private static String joinedNumber(String rest) {
        String lower = rest.toLowerCase(Locale.ROOT);
        boolean joinContext = lower.contains("joined") || lower.contains("added")
                || rest.contains("انضم") || rest.contains("أضاف") || rest.contains("اضاف")
                || rest.contains("تمت إضافة") || rest.contains("تمت اضافة");
        if (!joinContext) return null;
        Matcher matcher = PHONE_LIKE.matcher(rest);
        while (matcher.find()) {
            String candidate = matcher.group().trim();
            // Must look international or clearly grouped, not a bare date/time.
            if ((candidate.startsWith("+") || candidate.startsWith("00")
                    || candidate.contains(" ") || candidate.contains("-"))
                    && PhoneNumbers.isValid(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /** True when the whole sender field is a phone number, not a name. */
    static boolean isPhoneSender(String sender) {
        String s = sender.trim();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.digit(c, 10) >= 0) continue;
            if (c == '+' && i == 0) continue;
            if (c == ' ' || c == '-' || c == '(' || c == ')') continue;
            return false;
        }
        return PhoneNumbers.isValid(s);
    }

    private static void addCandidate(Result result,
                                     Map<String, CsvCodec.ImportRow> byKey,
                                     String name, String phone, String defaultCode) {
        if (!PhoneNumbers.isValid(phone, defaultCode)) {
            result.ignoredLines++;
            return;
        }
        String key = PhoneNumbers.canonicalKey(phone, defaultCode);
        CsvCodec.ImportRow existing = byKey.get(key);
        if (existing != null) {
            result.duplicateInFile++;
            if (existing.name.isEmpty() && name != null && !name.isEmpty()) {
                byKey.put(key, new CsvCodec.ImportRow(name, existing.phone, ""));
            }
            return;
        }
        byKey.put(key, new CsvCodec.ImportRow(
                name == null ? "" : name, PhoneNumbers.display(phone), ""));
    }

    /** Strips BOM/direction marks and unifies exotic spaces. */
    static String normalize(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\uFEFF' || c == '\u200E' || c == '\u200F' || c == '\u061C') continue;
            if (c == '\u00A0' || c == '\u202F' || c == '\u2009') c = ' ';
            int digit = Character.digit(c, 10);
            if (digit >= 0 && c > 127) c = (char) ('0' + digit);
            if (c == '\r') continue;
            out.append(c);
        }
        return out.toString();
    }

    /** True when text looks like a WhatsApp chat export (has header lines). */
    public static boolean looksLikeChatExport(String text) {
        if (text == null) return false;
        int checked = 0;
        for (String line : normalize(text).split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (headerRest(trimmed) != null) return true;
            if (++checked >= 20) return false;
        }
        return false;
    }

    // ------------------------------------------------------------ zip choice

    /**
     * Picks the chat text entry inside an exported-chat zip: prefers
     * "_chat.txt", then a "WhatsApp Chat…"/"محادثة…" name, then any .txt.
     * Returns null when the zip holds no text entry.
     */
    public static String chooseChatEntry(List<String> entryNames) {
        if (entryNames == null) return null;
        List<String> txt = new ArrayList<>();
        for (String name : entryNames) {
            if (name == null) continue;
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith("/") || lower.startsWith("__macosx/")) continue;
            if (lower.endsWith(".txt")) txt.add(name);
        }
        if (txt.isEmpty()) return null;
        for (String name : txt) {
            String base = name.substring(name.lastIndexOf('/') + 1);
            if (base.equalsIgnoreCase("_chat.txt")) return name;
        }
        for (String name : txt) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.contains("whatsapp chat") || name.contains("محادثة")) return name;
        }
        txt.sort(String.CASE_INSENSITIVE_ORDER);
        return txt.get(0);
    }

    /**
     * Default group/list name from an export file name:
     * "WhatsApp Chat with Family.zip" -> "Family", "_chat.txt" -> "".
     */
    public static String defaultGroupName(String fileName) {
        if (fileName == null) return "";
        String name = fileName.trim();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        String[] prefixes = {
                "WhatsApp Chat with ", "WhatsApp Chat - ", "WhatsApp Chat ",
                "محادثة واتساب مع ", "محادثة WhatsApp مع ", "دردشة واتساب مع "};
        for (String prefix : prefixes) {
            if (name.regionMatches(true, 0, prefix, 0, prefix.length())) {
                name = name.substring(prefix.length());
                break;
            }
        }
        name = name.trim();
        if (name.equalsIgnoreCase("_chat") || name.equalsIgnoreCase("chat")) return "";
        return name;
    }

    // ------------------------------------------------------------------- VCF

    /**
     * Parses vCard text: FN (or N), every TEL per card, CATEGORIES / our own
     * NOTE group, line folding, CHARSET and QUOTED-PRINTABLE values.
     */
    public static Result parseVcf(String text, String defaultCode) {
        Result result = new Result();
        if (text == null || text.isEmpty()) return result;
        Map<String, CsvCodec.ImportRow> byKey = new LinkedHashMap<>();
        Set<String> names = new LinkedHashSet<>();

        String name = "";
        String group = "";
        List<String> phones = new ArrayList<>();
        boolean inCard = false;

        for (String line : unfold(text)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String upper = trimmed.toUpperCase(Locale.ROOT);
            if (upper.equals("BEGIN:VCARD")) {
                inCard = true;
                name = "";
                group = "";
                phones = new ArrayList<>();
                continue;
            }
            if (upper.equals("END:VCARD")) {
                if (inCard) {
                    if (phones.isEmpty()) {
                        if (!name.isEmpty()) names.add(name);
                        else result.ignoredLines++;
                    }
                    for (String phone : phones) {
                        addCandidate(result, byKey, name, phone, defaultCode);
                        // Preserve the card's group on the stored candidate.
                        String key = PhoneNumbers.canonicalKey(phone, defaultCode);
                        CsvCodec.ImportRow row = byKey.get(key);
                        if (row != null && row.groupName.isEmpty() && !group.isEmpty()) {
                            byKey.put(key, new CsvCodec.ImportRow(row.name, row.phone, group));
                        }
                    }
                }
                inCard = false;
                continue;
            }
            if (!inCard) {
                result.ignoredLines++;
                continue;
            }
            int colon = trimmed.indexOf(':');
            if (colon < 0) {
                result.ignoredLines++;
                continue;
            }
            String head = trimmed.substring(0, colon);
            String value = trimmed.substring(colon + 1);
            String[] headParts = head.split(";");
            String field = headParts[0].trim().toUpperCase(Locale.ROOT);
            // Strip group prefix like "item1.TEL".
            int dot = field.lastIndexOf('.');
            if (dot >= 0) field = field.substring(dot + 1);
            String decoded = decodeVcfValue(value, headParts);
            switch (field) {
                case "FN":
                    if (name.isEmpty()) name = decoded.trim();
                    break;
                case "N":
                    if (name.isEmpty()) {
                        String[] parts = decoded.split(";", -1);
                        String family = parts.length > 0 ? parts[0].trim() : "";
                        String given = parts.length > 1 ? parts[1].trim() : "";
                        name = (given + " " + family).trim();
                    }
                    break;
                case "TEL": {
                    String phone = decoded.trim();
                    if (phone.regionMatches(true, 0, "tel:", 0, 4)) {
                        phone = phone.substring(4);
                    }
                    int semi = phone.indexOf(';');
                    if (semi >= 0) phone = phone.substring(0, semi);
                    if (!phone.isEmpty()) phones.add(phone.trim());
                    break;
                }
                case "CATEGORIES":
                    if (group.isEmpty()) {
                        group = decoded.split("[,;]", -1)[0].trim();
                    }
                    break;
                case "NOTE":
                    if (group.isEmpty() && decoded.trim().startsWith("المجموعة:")) {
                        group = decoded.trim().substring("المجموعة:".length()).trim();
                    }
                    break;
                default:
                    break;
            }
        }
        result.candidates.addAll(byKey.values());
        result.nameOnly.addAll(names);
        return result;
    }

    /** Joins folded lines (continuation starts with space/tab). */
    private static List<String> unfold(String text) {
        List<String> lines = new ArrayList<>();
        for (String raw : normalize(text).split("\n", -1)) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && !lines.isEmpty()) {
                int last = lines.size() - 1;
                lines.set(last, lines.get(last) + raw.substring(1));
            } else {
                lines.add(raw);
            }
        }
        return lines;
    }

    private static String decodeVcfValue(String value, String[] headParts) {
        String charset = "UTF-8";
        boolean quotedPrintable = false;
        for (int i = 1; i < headParts.length; i++) {
            String param = headParts[i].trim().toUpperCase(Locale.ROOT);
            if (param.startsWith("CHARSET=")) {
                charset = headParts[i].trim().substring("CHARSET=".length())
                        .replace("\"", "");
            } else if (param.contains("QUOTED-PRINTABLE")) {
                quotedPrintable = true;
            }
        }
        String decoded = value;
        if (quotedPrintable) decoded = decodeQuotedPrintable(value, charset);
        return decoded.replace("\\n", "\n").replace("\\N", "\n")
                .replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\");
    }

    static String decodeQuotedPrintable(String value, String charsetName) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '=' && i + 2 < value.length()
                    && isHex(value.charAt(i + 1)) && isHex(value.charAt(i + 2))) {
                bytes.write(Integer.parseInt(value.substring(i + 1, i + 3), 16));
                i += 2;
            } else if (c == '=' && i == value.length() - 1) {
                // soft line break
            } else if (c == '_') {
                bytes.write(' ');
            } else {
                bytes.write((byte) c);
            }
        }
        try {
            return new String(bytes.toByteArray(), Charset.forName(charsetName));
        } catch (Exception e) {
            return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f');
    }

    // ------------------------------------------------------------ paste text

    private static final Pattern PASTE_CANDIDATE = Pattern.compile(
            "(\\+|00)?[\\d\\u0660-\\u0669\\u06F0-\\u06F9]"
                    + "[\\d\\u0660-\\u0669\\u06F0-\\u06F9 \\-()]{4,}"
                    + "[\\d\\u0660-\\u0669\\u06F0-\\u06F9]");

    /**
     * Extracts plausible phone numbers from pasted text. Accepts explicit
     * international (+/00), local trunk (0...), grouped numbers, and — only
     * with a default country code set — bare subscriber numbers. Dates,
     * times, and plain long order-like numbers are rejected as far as
     * reasonable. A name written before the number on the same line
     * ("أحمد: +967...") is kept.
     */
    public static Result extractFromPaste(String text, String defaultCode) {
        Result result = new Result();
        if (text == null || text.isEmpty()) return result;
        Map<String, CsvCodec.ImportRow> byKey = new LinkedHashMap<>();
        String code = PhoneNumbers.normalizeCode(defaultCode);

        for (String rawLine : normalize(text).split("\n", -1)) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            Matcher matcher = PASTE_CANDIDATE.matcher(line);
            boolean firstOnLine = true;
            boolean anyOnLine = false;
            while (matcher.find()) {
                String token = matcher.group().trim();
                // Part of a larger token (date, time, decimal, longer number)?
                char before = matcher.start() > 0 ? line.charAt(matcher.start() - 1) : ' ';
                char after = matcher.end() < line.length() ? line.charAt(matcher.end()) : ' ';
                if (isTokenChar(before) || isTokenChar(after)) {
                    result.ignoredLines++;
                    continue;
                }
                if (!isPlausiblePasteNumber(token, code)) {
                    result.ignoredLines++;
                    continue;
                }
                anyOnLine = true;
                String name = "";
                if (firstOnLine) {
                    name = nameBefore(line.substring(0, matcher.start()));
                }
                firstOnLine = false;
                addCandidate(result, byKey, name, token, defaultCode);
            }
            if (!anyOnLine && containsDigit(line)) {
                // A line with digits but no accepted number (date, order...).
                // Already counted per rejected token when there was one.
            }
        }
        result.candidates.addAll(byKey.values());
        return result;
    }

    private static boolean isTokenChar(char c) {
        return Character.digit(c, 10) >= 0 || c == '/' || c == ':' || c == '.';
    }

    private static boolean containsDigit(String line) {
        for (int i = 0; i < line.length(); i++) {
            if (Character.digit(line.charAt(i), 10) >= 0) return true;
        }
        return false;
    }

    static boolean isPlausiblePasteNumber(String token, String normalizedCode) {
        String digits = PhoneNumbers.asciiDigits(token);
        if (digits.length() < 7 || digits.length() > 15) return false;
        if (allSameDigit(digits) || isSequential(digits)) return false;
        boolean grouped = token.contains(" ") || token.contains("-")
                || token.contains("(");
        if (token.startsWith("+")) {
            return digits.length() >= 8 && !digits.startsWith("0");
        }
        if (digits.startsWith("00")) {
            return digits.length() >= 10;
        }
        if (digits.startsWith("0")) {
            // Local trunk form, e.g. 0777 000 001 / 0501234567.
            return digits.length() >= 9 && digits.length() <= 11;
        }
        if (!normalizedCode.isEmpty()) {
            if (digits.startsWith(normalizedCode)
                    && digits.length() >= normalizedCode.length() + 7) {
                return true; // bare international with the user's own code
            }
            // Bare subscriber number only when grouped or short enough to be
            // a subscriber number, never a long bare order-like string.
            return digits.length() <= 10 && (grouped || digits.length() <= 9);
        }
        // No default code: only clearly grouped long numbers pass; a bare
        // long digit string is treated as an order/ID number, not a phone.
        return grouped && digits.length() >= 10;
    }

    private static boolean allSameDigit(String digits) {
        for (int i = 1; i < digits.length(); i++) {
            if (digits.charAt(i) != digits.charAt(0)) return false;
        }
        return digits.length() > 0;
    }

    private static boolean isSequential(String digits) {
        if (digits.length() < 8) return false;
        boolean ascending = true;
        boolean descending = true;
        for (int i = 1; i < digits.length(); i++) {
            int diff = digits.charAt(i) - digits.charAt(i - 1);
            if (diff != 1) ascending = false;
            if (diff != -1) descending = false;
        }
        return ascending || descending;
    }

    private static String nameBefore(String prefix) {
        String name = prefix.replaceAll("^[\\s\\-•*·\\d.)\\]]+", "")
                .replaceAll("[\\s:\\-–—,،]+$", "").trim();
        if (name.isEmpty() || name.length() > 40) return "";
        for (int i = 0; i < name.length(); i++) {
            if (Character.isLetter(name.charAt(i))) return name;
        }
        return "";
    }
}
