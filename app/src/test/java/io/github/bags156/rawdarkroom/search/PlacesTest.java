package io.github.bags156.rawdarkroom.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlacesTest {

    @Test
    public void knowsWhereAPhotoWasTaken() throws Exception {
        Places p = Places.get();
        int castle = p.at(55.9486f, -3.1999f);
        assertEquals("Edinburgh", p.name(castle));
        assertEquals("Scotland", p.stateOf(castle));
        assertEquals("United Kingdom", p.countryOf(castle));
        int square = p.at(36.3725f, -94.2088f);
        assertEquals("Bentonville", p.name(square));
        assertEquals("Arkansas", p.stateOf(square));
        assertEquals("Memphis", p.name(p.at(35.1495f, -90.049f)));
        assertEquals("in the middle of the Atlantic", -1, p.at(35f, -40f));
        assertEquals("no location", -1, p.at(Float.NaN, Float.NaN));
        assertEquals("a camera without a fix", -1, p.at(0f, 0f));
    }

    @Test
    public void findsPhotosByTownStateAndCountry() throws Exception {
        Places p = Places.get();
        float la = 55.9486f;
        float lo = -3.1999f;
        int town = p.at(la, lo);
        for (String s : new String[] {"edinburgh", "scotland", "uk", "united kingdom"}) {
            assertTrue(s, p.in(s, la, lo, town));
        }
        for (String s : new String[] {"glasgow", "england", "usa", "arkansas", "nowhere"}) {
            assertFalse(s, p.in(s, la, lo, town));
        }
        assertEquals("sao paulo", Places.plain("  S\u00e3o-Paulo "));
        assertEquals("st louis", Places.plain("St. Louis"));
    }

    @Test
    public void theDateLineIsNoWall() {
        assertEquals(22.2, Places.distance(0, 179.9, 0, -179.9), 0.5);
    }
}
