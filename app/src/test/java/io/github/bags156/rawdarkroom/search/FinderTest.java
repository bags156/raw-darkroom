package io.github.bags156.rawdarkroom.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import io.github.bags156.rawdarkroom.photo.Words;

public class FinderTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);

    private static final class Shot implements Finder.Photo {
        final long id;
        final String what;
        final LocalDate day;
        final String folder;

        Shot(long id, String what, LocalDate day, String folder) {
            this.id = id;
            this.what = what;
            this.day = day;
            this.folder = folder;
        }

        @Override
        public long id() {
            return id;
        }

        @Override
        public long taken() {
            return day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        }

        @Override
        public String folder() {
            return folder;
        }

        @Override
        public String toString() {
            return what;
        }
    }

    private final Finder finder = new Finder();
    private final List<Shot> shots = new ArrayList<>();

    /** Words stand in for the photo here: their fingerprints are of the same kind. */
    private void shot(String what, LocalDate day, float lat, float lon, String folder)
            throws Exception {
        Shot s = new Shot(shots.size() + 1, what, day, folder);
        shots.add(s);
        finder.add(s.id, 7, Words.get().search(what), lat, lon, Integer.MIN_VALUE);
    }

    private void fill() throws Exception {
        shot("dog", LocalDate.of(2026, 12, 20), 36.37f, -94.21f, "Camera");
        shot("castle", LocalDate.of(2025, 9, 3), 55.95f, -3.2f, "Camera");
        shot("dog", LocalDate.of(2025, 9, 2), 55.95f, -3.2f, "Camera");
        shot("birthday cake", LocalDate.of(2024, 7, 4), Float.NaN, Float.NaN, "WhatsApp Images");
        shot("car", LocalDate.of(2026, 1, 5), 35.15f, -90.05f, "Camera");
        shot("snowy mountain", LocalDate.of(2023, 1, 5), Float.NaN, Float.NaN, "Camera");
    }

    private String found(String text) throws Exception {
        return finder.find(text, shots, TODAY).photos.toString();
    }

    @Test
    public void findsThingsPlacesAndDates() throws Exception {
        fill();
        assertEquals("[dog, dog]", found("dog"));
        assertEquals("[dog, dog]", found("Photos of my dogs"));
        assertEquals("[castle, dog]", found("Edinburgh"));
        assertEquals("[castle, dog]", found("photos from Scotland"));
        assertEquals("[dog]", found("dog in Edinburgh"));
        assertEquals("[dog]", found("dog in bentonville arkansas"));
        assertEquals("[castle, dog]", found("september 2025"));
        assertEquals("[dog]", found("dog september 2025"));
        assertEquals("[birthday cake]", found("july 4"));
        assertEquals("[birthday cake]", found("whatsapp images"));
        assertEquals("[dog]", found("last weekend"));
        assertEquals(6, finder.find("", shots, TODAY).photos.size());
        assertEquals("[]", found("yesterday"));
    }

    @Test
    public void saysWhenNothingFits() throws Exception {
        fill();
        Finder.Result<Shot> r = finder.find("dog", shots, TODAY);
        assertTrue(r.sure && r.ranked);
        r = finder.find("tax form on a clipboard", shots, TODAY);
        assertFalse(r.sure);
        assertEquals("the closest are shown", 6, r.photos.size());
    }

    @Test
    public void photosNotYetSeenAreLeftOutOfRankingsOnly() throws Exception {
        fill();
        shots.add(new Shot(99, "new", TODAY, "Camera"));
        assertEquals("[dog, dog]", found("dog"));
        assertEquals("[new]", found("today"));
    }

    /** Android may only know when a file was copied to the phone. */
    @Test
    public void theDayAPhotoCarriesCounts() throws Exception {
        fill();
        finder.add(1, 7, Words.get().search("dog"), Float.NaN, Float.NaN,
                (int) LocalDate.of(2019, 5, 6).toEpochDay());
        assertEquals("[dog]", found("may 2019"));
        assertEquals("[]", found("december 2026"));
    }

    @Test
    public void suggestsWhatIsThere() throws Exception {
        fill();
        List<String> s = finder.suggestions(shots, 6);
        assertEquals("Edinburgh", s.get(0));
        assertTrue(s.toString(), s.contains("Dogs") && !s.contains("Cats"));
    }

    @Test
    public void remembers() throws Exception {
        fill();
        finder.add(50, 8, null, 1f, 2f, 3);
        File f = File.createTempFile("finder", null);
        finder.save(f);
        Finder again = new Finder();
        again.load(f);
        assertEquals(7, again.size());
        assertTrue(again.knows(1, 7) && again.knows(50, 8));
        assertFalse("changed since", again.knows(1, 9));
        assertEquals("[dog]", again.find("dog in Edinburgh", shots, TODAY).photos.toString());
        assertTrue(again.keepOnly(Arrays.asList(1L, 2L)));
        assertEquals(2, again.size());
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "rw")) {
            r.setLength(r.length() / 2);
        }
        Finder broken = new Finder();
        broken.load(f);
        assertEquals("a file cut short is dropped", 0, broken.size());
        assertTrue(f.delete());
    }
}
