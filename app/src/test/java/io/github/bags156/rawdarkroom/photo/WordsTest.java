package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WordsTest {

    /** What the original in Python makes of the same texts. */
    @Test
    public void readsLikeTheOriginal() throws Exception {
        Words w = Words.get();
        assertArrayEquals(new int[] {49406, 320, 1125, 539, 1929, 49407}, w.pieces("a photo of dog"));
        assertArrayEquals(new int[] {49406, 320, 1125, 539, 10525, 568, 15304, 536, 276, 990, 256,
                49407}, w.pieces("a photo of grandma's caf\u00e9 at 5pm!"));
        assertArrayEquals(new int[] {49406, 320, 1125, 539, 272, 273, 20023, 549, 6351, 261, 6522,
                867, 1464, 127, 253, 324, 2759, 49407},
                w.pieces("A photo of 12 xylophones & \u00fcbergro\u00dfe  fish"));
        float[] m = w.mark("a photo of toddler in a stroller");
        float[] first = {-0.0397f, -0.0028f, -0.0351f, -0.0482f, -0.0416f, 0.0688f};
        for (int i = 0; i < first.length; i++) {
            assertEquals("number " + i, first[i], m[i], 3e-4f);
        }
    }

    @Test
    public void anyTextIsFine() throws Exception {
        Words w = Words.get();
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            longText.append("word ");
        }
        for (String s : new String[] {"", " ", "'", "\ud83d\udc36", "\u0000", longText.toString()}) {
            float[] v = w.search(s);
            float sum = 0f;
            for (float x : v) {
                sum += x * x;
            }
            assertEquals(1f, sum, 1e-3f);
        }
    }

    @Test
    public void wordsFitTheirPictures() throws Exception {
        Rows rows = new Rows(null, 1);
        Retoucher r = Retoucher.get();
        float[] meadow = r.mark(Scenes.meadow(300, 225), Space.SRGB, rows);
        float[] portrait = r.mark(Scenes.portrait(256, 256), Space.SRGB, rows);
        Words w = Words.get();
        float[] field = w.search("a green field under a blue sky");
        float[] face = w.search("a face");
        assertTrue(dot(field, meadow) > dot(field, portrait) + 0.05f);
        assertTrue(dot(face, portrait) > dot(face, meadow) + 0.05f);
    }

    private static float dot(float[] a, float[] b) {
        float s = 0f;
        for (int i = 0; i < a.length; i++) {
            s += a[i] * b[i];
        }
        return s;
    }
}
