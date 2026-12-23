package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

public class EditTest {

    @Test
    public void ordinaryEditsAreLeftAloneAndWildOnesHeldBack() {
        float[] said = new float[Edit.SIZE];
        said[2] = 0.5f;
        assertEquals(4.5f, Edit.of(said, 1f, -1f, 0f)[2], 1e-4f);
        said[2] = 100f;
        assertEquals(15f, Edit.of(said, 1f, -1f, 0f)[2], 1e-3f);
        said[2] = -100f;
        assertEquals(-15f, Edit.of(said, 1f, -1f, 0f)[2], 1e-3f);
    }

    @Test
    public void theCurveNeverTurnsBack() {
        Random random = new Random(3);
        for (int n = 0; n < 300; n++) {
            float[] e = new float[Edit.SIZE];
            for (int i = 0; i < Edit.AREA; i++) {
                e[i] = 40f * (random.nextFloat() - 0.5f);
            }
            Edit.Curve c = new Edit.Curve(e);
            assertEquals(0f, c.at(0f), 0.01f);
            assertEquals(100f, c.at(100f), 6f);
            float before = 0f;
            for (float x = 0f; x <= 100f; x += 0.25f) {
                float y = c.at(x);
                assertTrue("falls at " + x, y > before - 1.5f);
                before = Math.max(before, y);
            }
        }
    }

    @Test
    public void aDarkeningEditSparesFaces() {
        float[] said = new float[Edit.SIZE];
        for (int i = 0; i < Edit.AREA; i++) {
            said[i] = -0.6f;
        }
        float skin = 45f;
        float[] e = Edit.of(said, 1f, skin, 1f);
        float is = new Edit.Curve(e).at(skin) + e[Edit.AREA + 4 * Edit.PERSON] + e[Edit.SKIN];
        assertEquals(skin + 1.5f, is, 0.01f);
        assertEquals("without a face nothing is added", 0f, Edit.of(said, 1f, -1f, 1f)[Edit.SKIN], 0f);
    }
}
