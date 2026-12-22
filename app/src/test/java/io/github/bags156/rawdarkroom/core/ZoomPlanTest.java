package io.github.bags156.rawdarkroom.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Choosing a lens for a zoom. */
public class ZoomPlanTest {

    private static ZoomPlan phone() {
        ZoomPlan p = new ZoomPlan();
        p.add("0", 1f);
        p.add("4", 3.5f);
        return p;
    }

    @Test
    public void theTelephotoTakesOverWhereItStarts() {
        assertEquals("0", phone().cameraFor(1f, "0"));
        assertEquals("0", phone().cameraFor(3.4f, "0"));
        assertEquals("4", phone().cameraFor(3.5f, "0"));
        assertEquals("4", phone().cameraFor(7f, "0"));
    }

    @Test
    public void pinchingAroundTheChangeDoesNotFlicker() {
        assertEquals("4", phone().cameraFor(3.42f, "4"));
        assertEquals("0", phone().cameraFor(3.2f, "4"));
        assertEquals("0", phone().cameraFor(3.42f, "0"));
    }

    @Test
    public void belowEveryLensTheCurrentOneStays() {
        assertEquals("0", phone().cameraFor(0.7f, "0"));
        ZoomPlan p = phone();
        p.add("3", 0.6f);
        assertEquals("3", p.cameraFor(0.7f, "0"));
    }

    @Test
    public void aLensThatCanZoomOutServesAllOfIt() {
        ZoomPlan p = new ZoomPlan();
        p.add("0", 0.67f, 1f);
        p.add("4", 3.5f);
        assertEquals("0", p.cameraFor(0.67f, "4"));
        assertEquals("0", p.cameraFor(1.5f, "4"));
        assertEquals(1f, p.startOf("0"), 0f);
    }

    @Test
    public void anUltrawideOfItsOwnServesBelowTheMainLens() {
        ZoomPlan p = new ZoomPlan();
        p.add("3", 0.7f);
        p.add("0", 1f, 1f);
        assertEquals("3", p.cameraFor(0.7f, "0"));
        assertEquals("3", p.cameraFor(0.9f, "0"));
        assertEquals("0", p.cameraFor(1f, "3"));
    }

    @Test
    public void buttonsUseTheNumbersPeopleKnow() {
        assertEquals(3.5f, ZoomPlan.known(3.39f), 0f);
        assertEquals(3f, ZoomPlan.known(3.08f), 0f);
        assertEquals(0.6f, ZoomPlan.known(0.62f), 0f);
        assertEquals(4.2f, ZoomPlan.known(4.2f), 1e-6f);
    }
}
