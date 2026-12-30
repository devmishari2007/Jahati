package com.wasil.contacts;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class CsvCodecTest {

    // ------------------------------------------------------------- originals

    @Test
    public void parsesQuotedFieldsAndDoubledQuotes() {
        List<List<String>> rows = CsvCodec.parse("name,phone,group\r\n\"سارة، علي\",+15551234567,\"أصدقاء\"\r\n\"قال \"\"أهلاً\"\"\",1234567,\r\n");
        assertEquals(3, rows.size());
        assertEquals("سارة، علي", rows.get(1).get(0));
        assertEquals("قال \"أهلاً\"", rows.get(2).get(0));
    }

    @Test
    public void readsSemicolonSeparatedFileAndBom() {
        List<List<String>> rows = CsvCodec.parse("\uFEFFname;phone\nAli;1234567\n");
        assertEquals(2, rows.size());
        assertEquals("Ali", rows.get(1).get(0));
        assertEquals("1234567", rows.get(1).get(1));
    }

    @Test
    public void normalizesArabicDigitsForPhoneKey() {
        assertEquals("1234567890", PhoneNumbers.key("+١٢٣٤٥٦٧٨٩٠"));
        assertTrue(PhoneNumbers.isValid("٠٥٠١٢٣٤٥٦٧"));
    }

    // ---------------------------------------------------------------- decode

    @Test
    public void decodeUtf8Arabic() throws Exception {
        String text = "الاسم,الرقم\nسارة,0501234567\n";
        assertEquals(text, CsvCodec.decode(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void decodeWindows1256Fallback() throws Exception {
        String text = "الاسم,الرقم\nسارة علي,0501234567\nمحمد,0559876543\n";
        byte[] bytes = text.getBytes("windows-1256");
        assertEquals(text, CsvCodec.decode(bytes));
    }

    @Test
    public void decodeUtf16LeBom() {
        String text = "name,phone\nAli,0501234567\n";
        byte[] body = text.getBytes(StandardCharsets.UTF_16LE);
        byte[] bytes = new byte[body.length + 2];
        bytes[0] = (byte) 0xFF;
        bytes[1] = (byte) 0xFE;
        System.arraycopy(body, 0, bytes, 2, body.length);
        assertEquals(text, CsvCodec.decode(bytes));
    }

    @Test
    public void decodeUtf16BeBom() {
        String text = "name,phone\nسارة,0501234567\n";
        byte[] body = text.getBytes(StandardCharsets.UTF_16BE);
        byte[] bytes = new byte[body.length + 2];
        bytes[0] = (byte) 0xFE;
        bytes[1] = (byte) 0xFF;
        System.arraycopy(body, 0, bytes, 2, body.length);
        assertEquals(text, CsvCodec.decode(bytes));
    }

    @Test
    public void decodeUtf8Bom() {
        String text = "name,phone\nAli,0501234567\n";
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[body.length + 3];
        bytes[0] = (byte) 0xEF;
        bytes[1] = (byte) 0xBB;
        bytes[2] = (byte) 0xBF;
        System.arraycopy(body, 0, bytes, 3, body.length);
        assertEquals(text, CsvCodec.decode(bytes));
    }

    // --------------------------------------------------------------- mapping

    @Test
    public void mapsSinglePhoneColumn() {
        List<CsvCodec.ImportRow> rows = CsvCodec.mapRows(
                CsvCodec.parse("0501234567\n0559876543\n"));
        assertEquals(2, rows.size());
        assertEquals("", rows.get(0).name);
        assertEquals("0501234567", rows.get(0).phone);
        assertEquals("0559876543", rows.get(1).phone);
    }

    @Test
    public void mapsArabicHeaders() {
        List<CsvCodec.ImportRow> rows = CsvCodec.mapRows(
                CsvCodec.parse("الاسم,الرقم,المجموعة\nسارة,0501234567,أصدقاء\n"));
        assertEquals(1, rows.size());
        assertEquals("سارة", rows.get(0).name);
        assertEquals("0501234567", rows.get(0).phone);
        assertEquals("أصدقاء", rows.get(0).groupName);
    }

    @Test
    public void mapsHeadersInAnyOrder() {
        List<CsvCodec.ImportRow> rows = CsvCodec.mapRows(
                CsvCodec.parse("phone,group,name\n0501234567,عمل,سارة\n"));
        assertEquals(1, rows.size());
        assertEquals("سارة", rows.get(0).name);
        assertEquals("0501234567", rows.get(0).phone);
        assertEquals("عمل", rows.get(0).groupName);
    }

    @Test
    public void mapsHeaderlessNameFirstAndPhoneFirst() {
        List<CsvCodec.ImportRow> rows = CsvCodec.mapRows(CsvCodec.parse(
                "سارة,0501234567,أصدقاء\n0559876543,محمد,عمل\n"));
        assertEquals(2, rows.size());
        assertEquals("سارة", rows.get(0).name);
        assertEquals("0501234567", rows.get(0).phone);
        assertEquals("محمد", rows.get(1).name);
        assertEquals("0559876543", rows.get(1).phone);
        assertEquals("عمل", rows.get(1).groupName);
    }

    @Test
    public void mapsTabSeparated() {
        List<CsvCodec.ImportRow> rows = CsvCodec.mapRows(
                CsvCodec.parse("name\tphone\nAli\t0501234567\n"));
        assertEquals(1, rows.size());
        assertEquals("Ali", rows.get(0).name);
        assertEquals("0501234567", rows.get(0).phone);
    }

    @Test
    public void phoneOnlyHeaderDoesNotBecomeName() {
        List<CsvCodec.ImportRow> rows = CsvCodec.mapRows(
                CsvCodec.parse("phone\n0501234567\n"));
        assertEquals(1, rows.size());
        assertEquals("", rows.get(0).name);
        assertEquals("0501234567", rows.get(0).phone);
    }

    // ---------------------------------------------------------------- export

    @Test
    public void csvExportHasBomForExcel() {
        String csv = CsvCodec.toCsv(Collections.singletonList(
                new ContactRecord(1, "سارة", "0501234567", "أصدقاء", 0)));
        assertTrue(csv.startsWith("\uFEFFname,phone,group"));
        assertTrue(csv.contains("سارة"));
    }

    @Test
    public void formulaInjectionGuardedAndRoundTrips() {
        List<ContactRecord> records = Arrays.asList(
                new ContactRecord(1, "=2+2", "0501234567", "@مجموعة", 0),
                new ContactRecord(2, "+سارة", "0559876543", "-عمل", 0));
        String csv = CsvCodec.toCsv(records);
        assertTrue(csv.contains("\"'=2+2\""));
        assertTrue(csv.contains("\"'@مجموعة\""));
        assertTrue(csv.contains("\"'+سارة\""));
        List<CsvCodec.ImportRow> rows = CsvCodec.mapRows(CsvCodec.parse(csv));
        assertEquals(2, rows.size());
        assertEquals("=2+2", rows.get(0).name);
        assertEquals("@مجموعة", rows.get(0).groupName);
        assertEquals("+سارة", rows.get(1).name);
        assertEquals("-عمل", rows.get(1).groupName);
    }

    @Test
    public void normalNamesAreNotGuarded() {
        assertEquals("سارة", CsvCodec.guardFormula("سارة"));
        assertEquals("Ali", CsvCodec.unguard("Ali"));
        assertEquals("'سارة", CsvCodec.unguard("'سارة"));
    }

    @Test
    public void vcardHasCharsetAndEscaping() {
        String vcf = CsvCodec.toVCard(Collections.singletonList(
                new ContactRecord(1, "سارة; علي, أ", "+966501234567", "أصدقاء", 0)));
        assertTrue(vcf.contains("FN;CHARSET=UTF-8:سارة\\; علي\\, أ"));
        assertTrue(vcf.contains("TEL;TYPE=CELL:+966501234567"));
        assertTrue(vcf.contains("NOTE;CHARSET=UTF-8:المجموعة: أصدقاء"));
        assertTrue(vcf.startsWith("BEGIN:VCARD"));
        assertTrue(vcf.trim().endsWith("END:VCARD"));
    }

    @Test
    public void exportImportRoundTripKeepsArabic() {
        List<ContactRecord> records = Arrays.asList(
                new ContactRecord(1, "سارة علي", "+966501234567", "أصدقاء", 0),
                new ContactRecord(2, "", "0559876543", "", 0));
        List<CsvCodec.ImportRow> rows =
                CsvCodec.mapRows(CsvCodec.parse(CsvCodec.toCsv(records)));
        assertEquals(2, rows.size());
        assertEquals("سارة علي", rows.get(0).name);
        assertEquals("+966501234567", rows.get(0).phone);
        assertEquals("أصدقاء", rows.get(0).groupName);
        assertEquals("0559876543", rows.get(1).phone);
    }
}
