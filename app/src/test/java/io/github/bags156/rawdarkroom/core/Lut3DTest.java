package io.github.bags156.rawdarkroom.core;

import static org.junit.Assert.assertArrayEquals;

import java.util.Random;

import org.junit.Test;

public class Lut3DTest {

    @Test
    public void identityTableLeavesColoursUnchanged() {
        Lut3D lut = Lut3D.identity(33);
        Random random = new Random(1);
        for (int n = 0; n < 5_000; n++) {
            float[] was = {random.nextFloat() * 255, random.nextFloat() * 255, random.nextFloat() * 255};
            float[] is = was.clone();
            lut.sample(is);
            assertArrayEquals(was, is, 0.01f);
        }
    }

    @Test
    public void linearTransformsAreReproducedExactlyBetweenNodes() {
        // Any affine map is reproduced exactly by tetrahedral interpolation.
        Lut3D lut = Lut3D.build(9, c -> {
            double r = c[0];
            double g = c[1];
            double b = c[2];
            c[0] = 0.1 + 0.5 * r + 0.2 * g + 0.1 * b;
            c[1] = 0.05 + 0.1 * r + 0.6 * g + 0.2 * b;
            c[2] = 0.2 + 0.3 * r + 0.1 * g + 0.3 * b;
        });
        Random random = new Random(2);
        for (int n = 0; n < 5_000; n++) {
            float r = random.nextFloat() * 255;
            float g = random.nextFloat() * 255;
            float b = random.nextFloat() * 255;
            float[] c = {r, g, b};
            lut.sample(c);
            assertArrayEquals(new float[] {25.5f + 0.5f * r + 0.2f * g + 0.1f * b,
                    12.75f + 0.1f * r + 0.6f * g + 0.2f * b, 51f + 0.3f * r + 0.1f * g + 0.3f * b},
                    c, 0.02f);
        }
    }

    @Test
    public void coloursOutOfRangeAreHeldAtTheEnds() {
        float[] c = {-20, 300, Float.NaN};
        Lut3D.identity(5).sample(c);
        assertArrayEquals(new float[] {0, 255, 0}, c, 0.01f);
    }
}
