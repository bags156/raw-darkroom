package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import io.github.bags156.rawdarkroom.photo.Scenes.Drawn;

import org.junit.Test;

public class TuneTest {

    private static final Rows ROWS = new Rows(null, 1);

    @Test
    public void tonesKeepTheirOrderAndTheirEnds() {
        for (float light = -1f; light <= 1f; light += 0.5f) {
            for (float contrast = -1f; contrast <= 1f; contrast += 0.5f) {
                float[] t = new Tune(light, contrast, 0f, 0f).tones(801, 8f);
                assertEquals(0f, t[0], 0f);
                assertEquals(100f, t[800], 1e-3f);
                for (int i = 1; i < t.length; i++) {
                    assertTrue(light + " " + contrast + " at " + i, t[i] > t[i - 1]);
                }
            }
        }
    }

    private static float[] middle(Retoucher.Plan plan, Look look, float strength, Tune tune, Drawn in)
            throws Exception {
        Drawn out = new Drawn(in.w, in.h);
        Retoucher.apply(plan, look, strength, tune, in, Space.SRGB, ROWS, out);
        float[][] rgb = new float[3][in.w * in.h];
        for (int i = 0; i < out.px.length; i++) {
            for (int c = 0; c < 3; c++) {
                rgb[c][i] = out.px[i] >> 16 - 8 * c & 255;
            }
        }
        float[][] lab = Space.lab(rgb);
        float[] mean = new float[4];
        for (int i = 0; i < out.px.length; i++) {
            for (int c = 0; c < 3; c++) {
                mean[c] += lab[c][i] / out.px.length;
            }
            mean[3] += (float) Math.hypot(lab[1][i], lab[2][i]) / out.px.length;
        }
        return mean;
    }

    @Test
    public void eachSliderDoesWhatItSays() throws Exception {
        Drawn in = Scenes.room(160, 200);
        Retoucher.Plan plan = Retoucher.get().study(in, Space.SRGB, ROWS);
        Look look = plan.looks(null).get(0);
        float[] as = middle(plan, look, 1f, Tune.NONE, in);
        assertTrue(middle(plan, look, 1f, new Tune(0.5f, 0, 0, 0), in)[0] > as[0] + 5);
        assertTrue(middle(plan, look, 1f, new Tune(-0.5f, 0, 0, 0), in)[0] < as[0] - 5);
        assertTrue(middle(plan, look, 1f, new Tune(0, 0, 0.5f, 0), in)[2] > as[2] + 4);
        assertTrue(middle(plan, look, 1f, new Tune(0, 0, -0.5f, 0), in)[2] < as[2] - 4);
        assertTrue(middle(plan, look, 1f, new Tune(0, 0, 0, 0.6f), in)[3] > as[3] * 1.12f);
        assertTrue(middle(plan, look, 1f, new Tune(0, 0, 0, -1f), in)[3] < 1f);
        // Next to nothing changes next to nothing, also with a look at half strength.
        for (float strength : new float[] {0f, 0.5f, 1f}) {
            float[] a = middle(plan, look, strength, Tune.NONE, in);
            float[] b = middle(plan, look, strength, new Tune(0.001f, 0, 0, 0), in);
            for (int c = 0; c < 4; c++) {
                assertEquals("at " + strength, a[c], b[c], 1f);
            }
        }
    }

    /** Straight from the sensor, a photo is dark and flat. */
    @Test
    public void aDarkRawPhotoGetsLight() throws Exception {
        Drawn in = Scenes.room(160, 200);
        Drawn dark = new Drawn(in.w, in.h);
        for (int i = 0; i < in.px.length; i++) {
            int p = 0xFF000000;
            for (int s = 0; s <= 16; s += 8) {
                p |= Math.round(Space.shown(Space.LIGHT[in.px[i] >> s & 255] * 0.2f)) << s;
            }
            dark.px[i] = p;
        }
        Retoucher.Plan plan = Retoucher.get().study(dark, Space.SRGB, ROWS, true);
        Retoucher.Plan plain = Retoucher.get().study(dark, Space.SRGB, ROWS, false);
        float raw = middle(plan, plan.looks(null).get(0), 1f, Tune.NONE, dark)[0];
        float photo = middle(plain, plain.looks(null).get(0), 1f, Tune.NONE, dark)[0];
        assertTrue(raw + " " + photo, raw > photo + 8 && raw < 75);
    }
}
