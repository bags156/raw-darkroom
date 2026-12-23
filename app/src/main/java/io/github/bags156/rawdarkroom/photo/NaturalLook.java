package io.github.bags156.rawdarkroom.photo;

import io.github.bags156.rawdarkroom.core.FilmLook;
import io.github.bags156.rawdarkroom.core.Lut3D;

/**
 * Sets the Natural look for each photo: firmer in fog, flat light and at night, where blacks should
 * be clean, calmer in lamp light, gentler where the scene has more contrast than a screen can show,
 * and richer where colours are muted.
 */
public final class NaturalLook implements Style.Look {

    /** Where the picture comes from. A phone's own frames already carry some contrast. */
    public enum Source { RAW, PHONE }

    private final Source source;
    private final float strength;

    public NaturalLook(Source source, float strength) {
        this.source = source;
        this.strength = strength;
    }

    @Override
    public Lut3D forScene(Scene scene) {
        return FilmLook.build(settings(scene));
    }

    @Override
    public double before(double out) {
        FilmLook.Settings s = settings(new Scene());
        return 255 * FilmLook.before(out / 255, s.tone * s.strength);
    }

    FilmLook.Settings settings(Scene scene) {
        FilmLook.Settings s = new FilmLook.Settings();
        boolean raw = source == Source.RAW;
        float flat = 1f - step(2.0f, 4.0f, scene.range);
        float harsh = step(5.5f, 9.0f, scene.range);
        s.tone = (raw ? 0.55f : 0.16f) * (1f + 0.18f * flat - 0.25f * harsh)
                * (1f + 0.35f * scene.night) * (1f - 0.6f * scene.lamp);
        float vivid = step(0.22f, 0.45f, scene.colourfulness);
        float muted = 1f - step(0.04f, 0.14f, scene.colourfulness);
        s.colour = 1.0f * (1f - 0.35f * vivid + 0.25f * muted)
                * (1f - 0.25f * scene.night) * (1f - 0.3f * scene.lamp);
        s.hue = 1.0;
        s.strength = strength;
        return s;
    }

    static float step(float from, float to, float x) {
        float t = Math.max(0f, Math.min(1f, (x - from) / (to - from)));
        return t * t * (3f - 2f * t);
    }
}
