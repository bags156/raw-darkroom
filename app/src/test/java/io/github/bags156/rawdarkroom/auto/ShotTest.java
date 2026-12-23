package io.github.bags156.rawdarkroom.auto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ShotTest {

    @Test
    public void nightIsToldByTheLightTheCameraNeeded() {
        assertEquals("sunshine", 0f, Shot.night(1 / 2000.0, 50, 1.8, false), 0f);
        assertEquals("an office", 0f, Shot.night(1 / 100.0, 400, 1.8, false), 0f);
        assertTrue("a street at night", Shot.night(1 / 10.0, 3200, 1.8, false) > 0.95f);
        assertEquals("a flash", 0f, Shot.night(1 / 10.0, 3200, 1.8, true), 0f);
        assertEquals("nothing known", 0f, Shot.night(0, 0, 0, false), 0f);
    }

    @Test
    public void mixingKeepsPartOfTheChange() {
        assertEquals(0xFF102030, Converter.mix(0xFF102030, 0xFFFFFFFF, 0));
        assertEquals(0xFFFFFFFF, Converter.mix(0xFF102030, 0xFFFFFFFF, 256));
        assertEquals(0xFF646464, Converter.mix(0xFF000000, 0xFFC8C8C8, 128));
    }
}
