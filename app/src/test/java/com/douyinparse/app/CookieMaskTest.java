package com.douyinparse.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.douyinparse.app.util.CookieMask;

import org.junit.Test;

public class CookieMaskTest {

    @Test
    public void previewKeepsFieldNamesButHidesValues() {
        String raw = "sessionid=super-secret-session-value; ttwid=1%7Cabcdefghijk; odin_tt=xyz";
        String preview = CookieMask.preview(raw);

        assertTrue(preview.contains("sessionid="));
        assertTrue(preview.contains("ttwid="));
        assertTrue(preview.contains("****"));
        assertFalse(preview.contains("super-secret-session-value"));
        assertFalse(preview.contains("1%7Cabcdefghijk"));
    }

    @Test
    public void previewLimitsFieldCount() {
        String raw = "a=123456789; b=123456789; c=123456789; d=123456789; e=123456789";
        String preview = CookieMask.preview(raw);
        assertTrue(preview.contains("共 5 项"));
        assertFalse(preview.contains("e="));
    }

    @Test
    public void diagnosticsNeverContainsRawValue() {
        String raw = "sessionid=deadbeef123456789; ttwid=secret";
        String value = CookieMask.forDiagnostics(raw);
        assertTrue(value.contains("sessionid=****"));
        assertFalse(value.contains("deadbeef123456789"));
        assertFalse(value.contains("secret"));
    }
}