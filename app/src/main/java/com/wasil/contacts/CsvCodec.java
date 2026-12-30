package com.wasil.contacts;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure CSV/VCF logic (JVM-testable): parsing, column mapping, decoding
 * (UTF-8 strict with Windows-1256 fallback, UTF-16 BOMs), Excel-friendly
 * export (UTF-8 BOM, spreadsheet formula-injection guard), and VCF output.
 */
public final class CsvCodec {
    private CsvCodec() {}

    /** One mapped import row; phone validity is judged by the caller/store. */
    public static final class ImportRow {
        public final String name;
        public final String phone;
        public final String groupName;

        public ImportRow(String name, String phone, String groupName) {
            this.name = name == null ? "" : name;
            this.phone = phone == null ? "" : phone;
            this.groupName = groupName == null ? "" : groupName;
        }
    }

    // ---------------------------------------------------------------- decode

    /**
     * Decodes imported file bytes: UTF-16 LE/BE and UTF-8 BOMs are honored;
     * otherwise strict UTF-8 is tried first and Windows-1256 (the encoding
     * Arabic Excel exports commonly use) is the fallback.
     */
    public static String decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        int offset = 0;
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException e) {
            try {
                return new String(bytes, offset, bytes.length - offset,
                        Charset.forName("windows-1256"));
            } catch (Exception ignored) {
                return new String(bytes, offset, bytes.length - offset, StandardCharsets.UTF_8);
            }
        }
    }

    // ----------------------------------------------------------------- parse

    public static List<List<String>> parse(String input) {
        List<List<String>> rows = new ArrayList<>();
        if (input == null || input.isEmpty()) return rows;
        String text = input.startsWith("\uFEFF") ? input.substring(1) : input;
        char delimiter = detectDelimiter(text);
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(c);
                }
            } else if (c == '"' && field.length() == 0) {
                quoted = true;
            } else if (c == delimiter) {
                row.add(field.toString());
                field.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                row.add(field.toString());
                field.setLength(0);
                if (!isBlank(row)) rows.add(row);
                row = new ArrayList<>();
            } else {
                field.append(c);
            }
        }
        row.add(field.toString());
        if (!isBlank(row)) rows.add(row);
        return rows;
    }

    // --------------------------------------------------------------- mapping

    /**
     * Maps parsed rows to contacts. Supports Arabic/English headers in any
     * order, headerless name,phone,group and phone,name,group (decided per
     * row), and a single phone-only column.
     */
    public static List<ImportRow> mapRows(List<List<String>> rows) {
        List<ImportRow> out = new ArrayList<>();
        if (rows == null || rows.isEmpty()) return out;

        int nameCol = -1, phoneCol = -1, groupCol = -1;
        List<String> first = rows.get(0);
        for (int i = 0; i < first.size(); i++) {
            String header = first.get(i).trim().toLowerCase(Locale.ROOT);
            if (header.isEmpty() || PhoneNumbers.isValid(header)) continue;
            if (nameCol < 0 && containsAny(header, "name", "contact", "اسم", "الاسم")) nameCol = i;
            else if (phoneCol < 0 && containsAny(header,
                    "phone", "mobile", "number", "tel", "رقم", "هاتف", "جوال", "موبايل")) phoneCol = i;
            else if (groupCol < 0 && containsAny(header,
                    "group", "source", "مجموعة", "مصدر", "تصنيف")) groupCol = i;
        }
        boolean hasHeader = nameCol >= 0 || phoneCol >= 0;
        if (hasHeader) {
            if (phoneCol < 0) phoneCol = firstUnused(first.size(), nameCol, groupCol);
            if (nameCol < 0) nameCol = firstUnused(first.size(), phoneCol, groupCol);
            if (groupCol < 0 && first.size() > 2) {
                groupCol = firstUnused(first.size(), nameCol, phoneCol);
            }
            for (int r = 1; r < rows.size(); r++) {
                List<String> row = rows.get(r);
                out.add(new ImportRow(
                        unguard(valueAt(row, nameCol).trim()),
                        valueAt(row, phoneCol).trim(),
                        unguard(valueAt(row, groupCol).trim())));
            }
            return out;
        }

        for (List<String> row : rows) {
            if (row.size() == 1) {
                out.add(new ImportRow("", row.get(0).trim(), ""));
                continue;
            }
            int nCol = 0, pCol = 1;
            if (PhoneNumbers.isValid(valueAt(row, 0)) && !PhoneNumbers.isValid(valueAt(row, 1))) {
                pCol = 0;
                nCol = 1;
            }
            out.add(new ImportRow(
                    unguard(valueAt(row, nCol).trim()),
                    valueAt(row, pCol).trim(),
                    unguard(valueAt(row, 2).trim())));
        }
        return out;
    }

    private static int firstUnused(int size, int a, int b) {
        for (int i = 0; i < size; i++) if (i != a && i != b) return i;
        return -1;
    }

    private static boolean containsAny(String value, String... candidates) {
        for (String candidate : candidates) if (value.contains(candidate)) return true;
        return false;
    }

    private static String valueAt(List<String> row, int index) {
        return index >= 0 && index < row.size() ? row.get(index) : "";
    }

    // ---------------------------------------------------------------- export

    /** CSV with UTF-8 BOM so Excel renders Arabic correctly. */
    public static String toCsv(List<ContactRecord> records) {
        StringBuilder out = new StringBuilder("\uFEFFname,phone,group\r\n");
        for (ContactRecord contact : records) {
            out.append(quote(guardFormula(contact.name))).append(',')
                    .append(quote(contact.phone)).append(',')
                    .append(quote(guardFormula(contact.groupName))).append("\r\n");
        }
        return out.toString();
    }

    /**
     * Neutralizes spreadsheet formula injection: a name/group starting with
     * =, +, - or @ (optionally after spaces) is prefixed with an apostrophe,
     * which Excel shows as text. {@link #unguard} reverses it on import.
     */
    public static String guardFormula(String value) {
        if (value == null || value.isEmpty()) return value == null ? "" : value;
        int i = 0;
        while (i < value.length() && (value.charAt(i) == ' ' || value.charAt(i) == '\t')) i++;
        if (i < value.length() && "=+-@".indexOf(value.charAt(i)) >= 0) {
            return "'" + value;
        }
        return value;
    }

    /** Reverses {@link #guardFormula} so an export/import round-trip is clean. */
    public static String unguard(String value) {
        if (value == null) return "";
        if (value.length() >= 2 && value.charAt(0) == '\''
                && "=+-@ \t".indexOf(value.charAt(1)) >= 0) {
            String rest = value.substring(1);
            int i = 0;
            while (i < rest.length() && (rest.charAt(i) == ' ' || rest.charAt(i) == '\t')) i++;
            if (i < rest.length() && "=+-@".indexOf(rest.charAt(i)) >= 0) return rest;
        }
        return value;
    }

    public static String toVCard(List<ContactRecord> records) {
        StringBuilder out = new StringBuilder();
        for (ContactRecord contact : records) {
            String name = contact.name.isEmpty() ? contact.phone : contact.name;
            out.append("BEGIN:VCARD\r\nVERSION:3.0\r\nFN;CHARSET=UTF-8:")
                    .append(vcardEscape(name))
                    .append("\r\nTEL;TYPE=CELL:").append(vcardEscape(contact.phone)).append("\r\n");
            if (!contact.groupName.isEmpty()) {
                out.append("NOTE;CHARSET=UTF-8:")
                        .append(vcardEscape("المجموعة: " + contact.groupName)).append("\r\n");
            }
            out.append("END:VCARD\r\n");
        }
        return out.toString();
    }

    private static String quote(String value) {
        String safe = value == null ? "" : value;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    private static String vcardEscape(String value) {
        return value.replace("\\", "\\\\")
                .replace("\r\n", "\\n").replace("\n", "\\n").replace("\r", "\\n")
                .replace(";", "\\;").replace(",", "\\,");
    }

    private static boolean isBlank(List<String> row) {
        for (String value : row) if (value != null && !value.trim().isEmpty()) return false;
        return true;
    }

    private static char detectDelimiter(String text) {
        int[] counts = new int[3]; // comma, semicolon, tab
        boolean quoted = false;
        for (int i = 0; i < text.length() && text.charAt(i) != '\n' && text.charAt(i) != '\r'; i++) {
            char c = text.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < text.length() && text.charAt(i + 1) == '"') i++;
                else quoted = !quoted;
            } else if (!quoted) {
                if (c == ',') counts[0]++;
                else if (c == ';') counts[1]++;
                else if (c == '\t') counts[2]++;
            }
        }
        int max = Math.max(counts[0], Math.max(counts[1], counts[2]));
        if (max == counts[2] && max > 0) return '\t';
        if (max == counts[1] && max > 0) return ';';
        return ',';
    }
}
