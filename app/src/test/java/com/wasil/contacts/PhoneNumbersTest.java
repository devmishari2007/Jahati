package com.wasil.contacts;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PhoneNumbersTest {

    @Test
    public void plusAndDoubleZeroUnify() {
        assertEquals(PhoneNumbers.key("+966501234567"),
                PhoneNumbers.key("00966501234567"));
        assertEquals("966501234567", PhoneNumbers.key("+966 50 123 4567"));
    }

    @Test
    public void localAndInternationalStayDistinctWithoutCode() {
        assertFalse(PhoneNumbers.key("0501234567")
                .equals(PhoneNumbers.key("+966501234567")));
    }

    @Test
    public void defaultCodeUnifiesAllForms() {
        String expected = "966501234567";
        assertEquals(expected, PhoneNumbers.canonicalKey("0501234567", "966"));
        assertEquals(expected, PhoneNumbers.canonicalKey("+966501234567", "966"));
        assertEquals(expected, PhoneNumbers.canonicalKey("00966501234567", "966"));
        assertEquals(expected, PhoneNumbers.canonicalKey("966501234567", "966"));
        assertEquals(expected, PhoneNumbers.canonicalKey("501234567", "966"));
    }

    @Test
    public void defaultCodeWorksForAnotherCountry() {
        assertEquals("967771234567", PhoneNumbers.canonicalKey("0771234567", "967"));
        assertEquals("967771234567", PhoneNumbers.canonicalKey("+967771234567", "967"));
    }

    @Test
    public void arabicAndPersianDigitsNormalize() {
        assertEquals("0501234567", PhoneNumbers.asciiDigits("٠٥٠١٢٣٤٥٦٧"));
        assertEquals("0501234567", PhoneNumbers.asciiDigits("۰۵۰۱۲۳۴۵۶۷"));
        assertEquals("966501234567",
                PhoneNumbers.canonicalKey("٠٥٠١٢٣٤٥٦٧", "٩٦٦"));
    }

    @Test
    public void displayKeepsPlusAndConvertsDoubleZero() {
        assertEquals("+966501234567", PhoneNumbers.display("00966501234567"));
        assertEquals("+966501234567", PhoneNumbers.display("+966 50-123-4567"));
        assertEquals("0501234567", PhoneNumbers.display("٠٥٠١٢٣٤٥٦٧"));
    }

    @Test
    public void internationalDigitsKnownOnlyWhenCertain() {
        assertEquals("966501234567",
                PhoneNumbers.internationalDigits("+966501234567", ""));
        assertEquals("966501234567",
                PhoneNumbers.internationalDigits("00966501234567", ""));
        assertEquals("966501234567",
                PhoneNumbers.internationalDigits("0501234567", "966"));
        assertEquals("", PhoneNumbers.internationalDigits("0501234567", ""));
    }

    @Test
    public void validityBounds() {
        assertTrue(PhoneNumbers.isValid("0501234567"));
        assertTrue(PhoneNumbers.isValid("+966501234567"));
        assertFalse(PhoneNumbers.isValid("12345"));
        assertFalse(PhoneNumbers.isValid("+966501234567890123"));
        assertFalse(PhoneNumbers.isValid(""));
        assertFalse(PhoneNumbers.isValid(null));
    }

    @Test
    public void codeNormalizationAndValidation() {
        assertEquals("966", PhoneNumbers.normalizeCode("+966"));
        assertEquals("966", PhoneNumbers.normalizeCode("00966"));
        assertEquals("", PhoneNumbers.normalizeCode(""));
        assertEquals("", PhoneNumbers.normalizeCode("0123"));
        assertEquals("", PhoneNumbers.normalizeCode("1234"));
        assertTrue(PhoneNumbers.isValidCode(""));
        assertTrue(PhoneNumbers.isValidCode("967"));
        assertFalse(PhoneNumbers.isValidCode("0"));
        assertFalse(PhoneNumbers.isValidCode("abcd"));
    }

    @Test
    public void searchTextDigitsNormalizeAndLikeEscapes() {
        assertEquals("بحث 050", PhoneNumbers.normalizeDigitsInText("بحث ٠٥٠"));
        assertEquals("100\\%\\_\\\\", PhoneNumbers.escapeLike("100%_\\"));
    }
}
