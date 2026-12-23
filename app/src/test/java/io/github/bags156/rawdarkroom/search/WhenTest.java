package io.github.bags156.rawdarkroom.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.LocalDate;
import java.util.List;

public class WhenTest {

    /** A Wednesday. */
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);

    private static void check(String text, String from, String to, String rest) {
        List<String> words = When.words(text);
        When w = When.find(words, TODAY);
        assertNotNull(text, w);
        assertEquals(text, LocalDate.parse(from), w.from);
        assertEquals(text, LocalDate.parse(to), w.to);
        assertEquals(text, rest, String.join(" ", words));
    }

    @Test
    public void readsDates() {
        check("yesterday", "2026-12-22", "2026-12-22", "");
        check("dog last week", "2026-12-14", "2026-12-20", "dog");
        check("last weekend", "2026-12-19", "2026-12-20", "");
        check("dogs from last summer", "2026-06-01", "2026-08-31", "dogs");
        check("last december", "2025-12-01", "2025-12-31", "");
        check("this winter", "2026-12-01", "2027-02-28", "");
        check("last winter", "2025-12-01", "2026-02-28", "");
        check("last fall", "2026-09-01", "2026-11-30", "");
        check("December 2025", "2025-12-01", "2025-12-31", "");
        check("the lake in july 2024", "2024-07-01", "2024-07-31", "the lake");
        check("july 4th, 2025", "2025-07-04", "2025-07-04", "");
        check("4 jul 2025", "2025-07-04", "2025-07-04", "");
        check("2023", "2023-01-01", "2023-12-31", "");
        check("last year", "2025-01-01", "2025-12-31", "");
        check("feb 2024", "2024-02-01", "2024-02-29", "");
    }

    @Test
    public void aMonthAloneIsThatMonthInEveryYear() {
        List<String> words = When.words("snow in january");
        When w = When.find(words, TODAY);
        assertEquals("snow", String.join(" ", words));
        assertTrue(w.has(LocalDate.of(2020, 1, 31)));
        assertTrue(w.has(LocalDate.of(2026, 1, 1)));
        assertFalse(w.has(LocalDate.of(2026, 2, 1)));
        When winter = When.find(When.words("winter"), TODAY);
        assertTrue(winter.has(LocalDate.of(2024, 12, 5)) && winter.has(LocalDate.of(2025, 2, 5)));
        assertFalse(winter.has(LocalDate.of(2024, 11, 30)));
        When fourth = When.find(When.words("july 4"), TODAY);
        assertTrue(fourth.has(LocalDate.of(2022, 7, 4)));
        assertFalse(fourth.has(LocalDate.of(2022, 7, 5)));
    }

    @Test
    public void whatIsNoDateIsLeftAlone() {
        for (String s : new String[] {"dog", "2 dogs", "marching band", "decorations", "12", "number 7",
                "last piece of cake", "this dog", "february 30 2024", "a 45 year old", "", "summers"}) {
            List<String> words = When.words(s);
            int n = words.size();
            When w = When.find(words, TODAY);
            if (!s.startsWith("february")) {
                assertNull(s, w);
                assertEquals(s, n, words.size());
            }
        }
    }
}
