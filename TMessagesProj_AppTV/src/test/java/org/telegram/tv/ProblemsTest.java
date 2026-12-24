package org.telegram.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class ProblemsTest {

    @Test
    public void mostRecentFirstAndLimited() {
        String saved = null;
        for (int i = 1; i <= Problems.MAX + 3; i++) saved = Problems.with(saved, "problema " + i, i);
        List<Problems.Problem> list = Problems.read(saved);
        assertEquals(Problems.MAX, list.size());
        assertEquals("problema " + (Problems.MAX + 3), list.get(0).what);
        assertEquals(Problems.MAX + 3, list.get(0).at);
    }

    @Test
    public void repeatsAreCounted() {
        String saved = Problems.with(null, "Il bot non risponde", 1);
        saved = Problems.with(saved, "Il bot non risponde", 2);
        saved = Problems.with(saved, "Il bot non risponde", 3);
        List<Problems.Problem> list = Problems.read(saved);
        assertEquals(1, list.size());
        assertEquals(3, list.get(0).times);
        assertEquals(3, list.get(0).at);
    }

    @Test
    public void longOrUnreadable() {
        String what = Problems.read(Problems.with(null, new String(new char[500]).replace('\0', 'x'), 1)).get(0).what;
        assertEquals(Problems.MAX_LENGTH, what.length());
        assertEquals("a b", Problems.read(Problems.with(null, " a\n  b ", 1)).get(0).what);
        assertTrue(Problems.read("not json").isEmpty());
        assertEquals(1, Problems.read(Problems.with("not json", "a", 1)).size());
    }

    @Test
    public void crashWithoutItsMessage() {
        Throwable crash = new RuntimeException("outer", new IllegalStateException("+39 333 1234567"));
        String text = Problems.describeCrash(crash);
        assertFalse(text, text.contains("333"));
        assertTrue(text, text.startsWith("Chiusura imprevista: IllegalStateException in ProblemsTest.crashWithoutItsMessage:"));
    }
}
