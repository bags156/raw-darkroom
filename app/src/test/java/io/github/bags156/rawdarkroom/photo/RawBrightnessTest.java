package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** RAW frames have no brightness of their own; these check where it comes from. */
public class RawBrightnessTest {

    private static final int W = 640;
    private static final int H = 480;
    private static final Rows ROWS = new Rows(null, 1);

    /** Average green of a part of the finished picture; bright above {@code horizon}, dark below. */
    private static double shown(int horizon, float sensorWhite, float expected, float night,
            int fromY, int toY) throws Exception {
        Merged m = Merged.fromLinear(W, H, (y, n, rgb) -> {
            for (int r = 0; r < n; r++) {
                for (int x = 0; x < W; x++) {
                    float v = y + r < horizon ? 0.13f
                            : 0.018f * (1 + 0.4f * (float) Math.sin(x * 0.2 + (y + r) * 0.13));
                    for (int c = 0; c < 3; c++) {
                        rgb[(r * W + x) * 3 + c] = v;
                    }
                }
            }
        }, ROWS);
        m.sensorWhite = sensorWhite;
        Style s = Style.camera(NaturalLook.Source.RAW, true, 1f);
        s.expected = expected;
        s.night = night;
        double[] sum = new double[1];
        Finisher.finish(m, s, ROWS, (argb, y, n) -> {
            for (int i = 0; i < n * W; i++) {
                if (y + i / W >= fromY && y + i / W < toY) {
                    sum[0] += (argb[i] >> 8) & 0xFF;
                }
            }
        });
        return sum[0] / W / (toY - fromY);
    }

    @Test
    public void aSkyThatFilledTheSensorIsWhiteNotGrey() throws Exception {
        double unknown = shown(300, 0f, 0f, 0f, 40, 260);
        double known = shown(300, 0.13f, 0f, 0f, 40, 260);
        assertTrue(unknown + " and " + known, known > 215 && known > unknown + 20);
    }

    @Test
    public void thePhonesMeterDecidesBetweenBrightAndDarkScenes() throws Exception {
        double stage = shown(0, 2f, 40, 0f, 40, 440);
        double usual = shown(0, 2f, 108, 0f, 40, 440);
        double snow = shown(0, 2f, 190, 0f, 40, 440);
        assertTrue(stage + " < " + usual + " < " + snow, stage < usual - 12 && usual < snow - 12);
    }

    @Test
    public void nightStaysNight() throws Exception {
        double day = shown(0, 2f, 0f, 0f, 40, 440);
        double night = shown(0, 2f, 0f, 1f, 40, 440);
        assertTrue(day + " and " + night, night < day - 25);
    }
}
