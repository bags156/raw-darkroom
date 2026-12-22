package io.github.bags156.rawdarkroom.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Which camera to use for a zoom. Each lens starts at its own magnification (0.6, 1, 3.5 times the
 * main lens) and can only crop from there, so the longest lens that still shows enough is best.
 */
public final class ZoomPlan {

    /** A lens keeps the picture until this far below its start, so pinching does not flicker. */
    private static final float SLACK = 0.96f;

    private final Map<String, Float> starts = new LinkedHashMap<>();
    /** Where a camera begins to serve, if it can zoom out from its start. */
    private final Map<String, Float> widest = new LinkedHashMap<>();

    /** @param start magnification of this camera at its own zoom of 1, compared with the main one */
    public void add(String cameraId, float start) {
        add(cameraId, start, start);
    }

    /** @param from smallest magnification it can show, below its start if it can zoom out */
    public void add(String cameraId, float from, float start) {
        starts.put(cameraId, start);
        widest.put(cameraId, from);
    }

    /** Magnification of a camera at its own zoom of 1. */
    public float startOf(String cameraId) {
        Float s = starts.get(cameraId);
        return s == null ? 1f : s;
    }

    /** The camera for a magnification, given the one in use. */
    public String cameraFor(float factor, String current) {
        String best = null;
        for (Map.Entry<String, Float> e : widest.entrySet()) {
            if (e.getValue() <= factor * 1.001f
                    && (best == null || startOf(e.getKey()) > startOf(best))) {
                best = e.getKey();
            }
        }
        if (best == null) {
            return current;
        }
        float mine = startOf(current);
        return starts.containsKey(current) && mine > startOf(best) && factor >= mine * SLACK
                ? current : best;
    }

    /** Lens makers round: 3.4 is sold as 3.5, and the buttons should say what people know. */
    public static float known(float factor) {
        for (float f : new float[] {0.6f, 2f, 3f, 3.5f, 5f}) {
            if (Math.abs(factor / f - 1f) < 0.045f) {
                return f;
            }
        }
        return Math.round(factor * 10f) / 10f;
    }
}
