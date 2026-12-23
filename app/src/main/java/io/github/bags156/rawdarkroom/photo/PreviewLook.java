package io.github.bags156.rawdarkroom.photo;

import io.github.bags156.rawdarkroom.core.Lut3D;

/**
 * A colour table that makes the live viewfinder look like the finished photo: the same contrast,
 * colourfulness and colour look, chosen for what is in view. The parts that depend on the scene or on several frames
 * (highlight recovery, regional tone, noise, detail) only happen in the photo.
 */
public final class PreviewLook {

    private PreviewLook() {
    }

    /** @param mix how the pro look mixes its tables for what is in view, or null for the usual */
    public static Lut3D build(final Style style, float[] mix) {
        final float[] rgb = new float[3];
        ProLook pro = style.pro > 0f ? ProLook.get() : null;
        final Lut3D look = pro != null ? (mix == null ? pro.usual(style.pro)
                : pro.table(mix, style.pro, 0f, ProLook.OPEN, style.finished))
                : (style.look == null ? null : style.look.forScene(new Scene()));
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
