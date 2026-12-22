package io.github.bags156.rawdarkroom.photo;

/** What the finishing step learned about a scene, for a look that adapts to it. */
public final class Scene {
    /** Typical brightness after exposure, in stops below white (about -2.5 for daylight). */
    public float key = -2.5f;
    /** Stops between the dark and the bright parts: 2 in fog, 5 on a normal day, 8 at a window. */
    public float range = 4.5f;
    /** Average colourfulness, 0 (grey) to about 0.5 (a flower market). */
    public float colourfulness = 0.18f;
    /** 0 in daylight to 1 at night, judged by how much light the camera needed. */
    public float night;
    /** 0 in daylight to 1 in lamp light. */
    public float lamp;
    /** Share of the picture taken up by faces, 0..1. */
    public float faces;
}
