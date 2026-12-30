package com.wasil.contacts;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Fictional numbers/names only. */
public class RecoveryImportTest {

    private static List<String> phones(RecoveryImport.Result result) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (CsvCodec.ImportRow row : result.candidates) out.add(row.phone);
        return out;
    }

    // ------------------------------------------------------ WhatsApp export

    @Test
    public void androidExportTakesSenderNumbersOnly() {
        String chat = "22/12/26, 6:20 PM - +967 700 000 001: مرحباً بالجميع\n"
                + "22/12/26, 6:21 PM - +967 700 000 002: رقمي الثاني +967 700 999 888\n"
                + "22/12/26, 6:22 PM - أحمد التجريبي: أهلاً\n";
        RecoveryImport.Result result = RecoveryImport.parseWhatsAppChat(chat, "");
        assertEquals(Arrays.asList("+967700000001", "+967700000002"), phones(result));
        // Number inside a message body must not become a contact.
        assertFalse(phones(result).contains("+967700999888"));
        assertEquals(Arrays.asList("أحمد التجريبي"), result.nameOnly);
    }

    @Test
    public void iosExportWithSecondsAndBrackets() {
        String chat = "[22/12/2026, 6:20:00 PM] +967 700 000 003: hello\n"
                + "[22/12/2026, 18:21:05] Sara Example: hi\n";
        RecoveryImport.Result result = RecoveryImport.parseWhatsAppChat(chat, "");
        assertEquals(Arrays.asList("+967700000003"), phones(result));
        assertEquals(Arrays.asList("Sara Example"), result.nameOnly);
    }

    @Test
    public void arabicLocaleMarkersAndDirectionMarks() {
        String chat = "\u200F٢٢/١٢/٢٠٢٦، ٦:٢٠ م - \u200E+967 700 000 004: سلام\n"
                + "22/12/2026, 6:21\u202Fص - +967 700 000 005: صباح الخير\n";
        RecoveryImport.Result result = RecoveryImport.parseWhatsAppChat(chat, "");
        assertEquals(Arrays.asList("+967700000004", "+967700000005"), phones(result));
    }

    @Test
    public void multilineBodiesAndSystemLinesAreIgnored() {
        String chat = "22/12/26, 6:20 PM - Messages and calls are end-to-end encrypted. Tap to learn more.\n"
                + "22/12/26, 6:21 PM - +967 700 000 006: سطر أول\n"
                + "سطر ثانٍ فيه رقم +967 700 111 222 لا يُلتقط\n"
                + "22/12/26, 6:22 PM - أحمد التجريبي changed the subject to \"اجتماع: غداً\"\n"
                + "22/12/26, 6:23 PM - أنت: تمام\n";
        RecoveryImport.Result result = RecoveryImport.parseWhatsAppChat(chat, "");
        assertEquals(Arrays.asList("+967700000006"), phones(result));
        assertTrue(result.nameOnly.isEmpty()); // أنت excluded, subject line skipped
        assertEquals(2, result.ignoredLines);
    }

    @Test
    public void joinedAndAddedSystemNumbersAreCaptured() {
        String chat = "22/12/26, 6:20 PM - +967 700 000 007 joined using this group's invite link\n"
                + "22/12/26, 6:21 PM - أحمد التجريبي added +967 700 000 008\n"
                + "22/12/26, 6:22 PM - أحمد التجريبي added سارة التجريبية\n";
        RecoveryImport.Result result = RecoveryImport.parseWhatsAppChat(chat, "");
        assertEquals(Arrays.asList("+967700000007", "+967700000008"), phones(result));
        assertEquals(1, result.ignoredLines);
    }

    @Test
    public void duplicatesInFileUnifyAcrossFormats() {
        String chat = "22/12/26, 6:20 PM - +967 700 000 009: واحد\n"
                + "22/12/26, 6:21 PM - 00967 700 000 009: اثنان\n"
                + "22/12/26, 6:22 PM - 0700 000 009: ثلاثة\n";
        RecoveryImport.Result withCode = RecoveryImport.parseWhatsAppChat(chat, "967");
        assertEquals(1, withCode.candidates.size());
        assertEquals(2, withCode.duplicateInFile);
        RecoveryImport.Result noCode = RecoveryImport.parseWhatsAppChat(chat, "");
        assertEquals(2, noCode.candidates.size()); // local form stays distinct
        assertEquals(1, noCode.duplicateInFile);
    }

    @Test
    public void namePlusNumberSenderKeepsBoth() {
        String chat = "22/12/26, 6:20 PM - سارة التجريبية +967 700 000 010: مرحبا\n";
        RecoveryImport.Result result = RecoveryImport.parseWhatsAppChat(chat, "");
        assertEquals(1, result.candidates.size());
        assertEquals("سارة التجريبية", result.candidates.get(0).name);
        assertEquals("+967700000010", result.candidates.get(0).phone);
    }

    @Test
    public void looksLikeChatExportDetectsHeaders() {
        assertTrue(RecoveryImport.looksLikeChatExport(
                "22/12/26, 6:20 PM - +967 700 000 001: hi"));
        assertFalse(RecoveryImport.looksLikeChatExport("مجرد نص عادي\nبلا توقيت"));
    }

    @Test
    public void chooseChatEntryPrefersUnderscoreChat() {
        assertEquals("_chat.txt", RecoveryImport.chooseChatEntry(
                Arrays.asList("IMG-001.jpg", "notes.txt", "_chat.txt")));
        assertEquals("WhatsApp Chat with Family.txt", RecoveryImport.chooseChatEntry(
                Arrays.asList("other.txt", "WhatsApp Chat with Family.txt")));
        assertEquals("a.txt", RecoveryImport.chooseChatEntry(
                Arrays.asList("b.txt", "a.txt", "photo.jpg")));
        assertNull(RecoveryImport.chooseChatEntry(Arrays.asList("photo.jpg")));
        assertNull(RecoveryImport.chooseChatEntry(null));
    }

    @Test
    public void defaultGroupNameStripsPrefixes() {
        assertEquals("Family", RecoveryImport.defaultGroupName(
                "WhatsApp Chat with Family.zip"));
        assertEquals("العائلة", RecoveryImport.defaultGroupName(
                "محادثة واتساب مع العائلة.txt"));
        assertEquals("", RecoveryImport.defaultGroupName("_chat.txt"));
        assertEquals("جهاتي", RecoveryImport.defaultGroupName("جهاتي.vcf"));
    }

    // ------------------------------------------------------------------- VCF

    @Test
    public void vcfParsesFnMultipleTelAndGroup() {
        String vcf = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN;CHARSET=UTF-8:أحمد التجريبي\r\n"
                + "TEL;TYPE=CELL:+967700000011\r\nTEL;TYPE=HOME:0700000012\r\n"
                + "CATEGORIES:العائلة\r\nEND:VCARD\r\n"
                + "BEGIN:VCARD\r\nFN:بلا رقم\r\nEND:VCARD\r\n";
        RecoveryImport.Result result = RecoveryImport.parseVcf(vcf, "967");
        assertEquals(2, result.candidates.size());
        assertEquals("أحمد التجريبي", result.candidates.get(0).name);
        assertEquals("العائلة", result.candidates.get(0).groupName);
        assertEquals(Arrays.asList("بلا رقم"), result.nameOnly);
    }

    @Test
    public void vcfQuotedPrintableAndFolding() {
        // FN is QP-encoded UTF-8 for "سارة"; TEL value is folded.
        String vcf = "BEGIN:VCARD\n"
                + "FN;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:=D8=B3=D8=A7=D8=B1=D8=A9\n"
                + "TEL;TYPE=CELL:+96770000\n 0013\n"
                + "NOTE;CHARSET=UTF-8:المجموعة: أصدقاء\n"
                + "END:VCARD\n";
        RecoveryImport.Result result = RecoveryImport.parseVcf(vcf, "");
        assertEquals(1, result.candidates.size());
        assertEquals("سارة", result.candidates.get(0).name);
        assertEquals("+967700000013", result.candidates.get(0).phone);
        assertEquals("أصدقاء", result.candidates.get(0).groupName);
    }

    @Test
    public void vcfNameFallbackAndTelUri() {
        String vcf = "BEGIN:VCARD\nN:التجريبي;سارة;;;\n"
                + "item1.TEL;VALUE=uri:tel:+967-700-000-014\nEND:VCARD\n";
        RecoveryImport.Result result = RecoveryImport.parseVcf(vcf, "");
        assertEquals(1, result.candidates.size());
        assertEquals("سارة التجريبي", result.candidates.get(0).name);
        assertEquals("+967700000014", result.candidates.get(0).phone);
    }

    // ----------------------------------------------------------------- paste

    @Test
    public void pasteExtractsInternationalAndLocal() {
        String text = "أحمد التجريبي: +967 700 000 015\n"
                + "سارة: 0700 000 016\n"
                + "اتصل على 00967 700 000 017 غداً\n";
        RecoveryImport.Result result = RecoveryImport.extractFromPaste(text, "967");
        assertEquals(3, result.candidates.size());
        assertEquals("أحمد التجريبي", result.candidates.get(0).name);
        assertEquals("سارة", result.candidates.get(1).name);
    }

    @Test
    public void pasteRejectsDatesTimesAndOrderNumbers() {
        String text = "التاريخ 22/12/2026 والساعة 6:20\n"
                + "رقم الطلب 123456789012\n"
                + "كود 7777777777\n"
                + "المبلغ 1500.50 ريال\n";
        RecoveryImport.Result result = RecoveryImport.extractFromPaste(text, "967");
        assertTrue(result.candidates.isEmpty());
    }

    @Test
    public void pasteBareSubscriberNeedsDefaultCode() {
        String text = "700000018\n700 000 019\n";
        assertTrue(RecoveryImport.extractFromPaste(text, "").candidates.isEmpty());
        RecoveryImport.Result withCode = RecoveryImport.extractFromPaste(text, "967");
        assertEquals(2, withCode.candidates.size());
    }

    @Test
    public void pasteDeduplicatesAndNormalizesArabicDigits() {
        String text = "+٩٦٧ ٧٠٠ ٠٠٠ ٠٢٠\n+967 700 000 020\n";
        RecoveryImport.Result result = RecoveryImport.extractFromPaste(text, "");
        assertEquals(1, result.candidates.size());
        assertEquals(1, result.duplicateInFile);
        assertEquals("+967700000020", result.candidates.get(0).phone);
    }
}
