package io.github.bags156.rawdarkroom.photo;

import io.github.bags156.rawdarkroom.core.Lut3D;

/**
 * A colour table that makes the live viewfinder look like the finished photo: the same contrast,
 * colourfulness and colour look. The parts that depend on the scene or on several frames
 * (highlight recovery, regional tone, noise, detail) only happen in the photo.
 */
public final class PreviewLook {

    private PreviewLook() {
    }

    public static Lut3D build(final Style style) {
        final float[] rgb = new float[3];
        final Lut3D look = style.look == null ? null : style.look.forScene(new Scene());
        return Lut3D.build(33, c -> {
            float r = Curves.linear((float) c[0] * 255f);
            float g = Curves.linear((float) c[1] * 255f);
            float b = Curves.linear((float) c[2] * 255f);
            float own = Finisher.brightness(r, g, b);
            float gain = own < 1e-5f ? 1f : (float) (Finisher.contrast(style, own) / own);
            Finisher.colour(style, r * gain, g * gain, b * gain, rgb);
            for (int i = 0; i < 3; i++) {
                rgb[i] = Curves.encoded(rgb[i]);
            }
            if (look != null) {
                look.sample(rgb);
            }
            for (int i = 0; i < 3; i++) {
                c[i] = rgb[i] / 255.0;
            }
        });
    }
}
