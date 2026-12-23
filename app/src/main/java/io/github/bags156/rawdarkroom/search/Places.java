package io.github.bags156.rawdarkroom.search;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The towns of the world, for telling where a photo was taken without asking the Internet. Data:
 * GeoNames (geonames.org), CC BY 4.0. Towns from 5,000 people, in the USA from 1,000.
 */
public final class Places {

    private static final String FILE = "places.bin";
    /** Further than this from any town, a photo is nowhere in particular. Kilometres. */
    private static final double FAR = 60;

    private static SoftReference<Places> loaded = new SoftReference<>(null);

    private final String[] countries;
    private final String[] states;
    private final int[] stateCountry;
    private final String[] names;
    /** Sorted by latitude. */
    private final float[] lat;
    private final float[] lon;
    private final int[] state;
    /** How far a town reaches, in kilometres. */
    private final float[] reach;
    /** Names as people type them, and what carries them. */
    private final Map<String, List<Integer>> towns = new HashMap<>();
    private final Map<String, List<Integer>> areas = new HashMap<>();

    /** The list that ships with the app. */
    public static synchronized Places get() throws IOException {
        Places p = loaded.get();
        if (p == null) {
            InputStream in = Places.class.getResourceAsStream(FILE);
            if (in == null) {
                throw new IOException(FILE + " is missing");
            }
            try (DataInputStream d = new DataInputStream(new BufferedInputStream(in, 1 << 16))) {
                p = new Places(d);
            }
            loaded = new SoftReference<>(p);
        }
        return p;
    }

    private Places(DataInputStream d) throws IOException {
        if (d.readInt() != 0x504c4331) { // "PLC1"
            throw new IOException("not a list of places");
        }
        countries = new String[d.readInt()];
        states = new String[d.readInt()];
        int n = d.readInt();
        stateCountry = new int[states.length];
        for (int i = 0; i < countries.length; i++) {
            countries[i] = d.readUTF();
            areas.computeIfAbsent(plain(countries[i]), k -> new ArrayList<>()).add(-1 - i);
        }
        for (int i = 0; i < states.length; i++) {
            stateCountry[i] = d.readUnsignedByte();
            states[i] = d.readUTF();
            if (!states[i].isEmpty()) {
                areas.computeIfAbsent(plain(states[i]), k -> new ArrayList<>()).add(i);
            }
        }
        String[][] other = {{"usa", "united states"}, {"us", "united states"},
                {"america", "united states"}, {"uk", "united kingdom"},
                {"great britain", "united kingdom"}, {"britain", "united kingdom"},
                {"holland", "netherlands"}, {"the netherlands", "netherlands"}};
        for (String[] o : other) {
            if (areas.containsKey(o[1]) && !areas.containsKey(o[0])) {
                areas.put(o[0], areas.get(o[1]));
            }
        }
        lat = new float[n];
        lon = new float[n];
        state = new int[n];
        reach = new float[n];
        for (int i = 0; i < n; i++) {
            lat[i] = d.readShort() * (90f / 32767);
            lon[i] = d.readShort() * (180f / 32767);
            state[i] = d.readUnsignedShort();
            double people = Math.pow(10, d.readUnsignedByte() / 25.0);
            reach[i] = (float) Math.min(35, 3 + Math.sqrt(people) / 25);
        }
        names = new String[n];
        for (int i = 0; i < n; i++) {
            names[i] = d.readUTF();
            towns.computeIfAbsent(plain(names[i]), k -> new ArrayList<>(1)).add(i);
        }
    }

    /** "München " -> "munchen". */
    static String plain(String name) {
        String s = Normalizer.normalize(name.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                b.append(c == '\u00df' ? "ss" : c);
            } else if ((Character.isWhitespace(c) || c == '-') && b.length() > 0
                    && b.charAt(b.length() - 1) != ' ') {
                b.append(' ');
            }
        }
        return b.toString().trim();
    }

    /** The town a photo was taken in or near, or -1. A large one counts from further away. */
    public int at(float la, float lo) {
        if (Float.isNaN(la) || Float.isNaN(lo) || la == 0f && lo == 0f) {
            return -1;
        }
        double band = FAR / 111;
        int from = first((float) (la - band));
        int best = -1;
        double least = Double.MAX_VALUE;
        for (int i = from; i < lat.length && lat[i] <= la + band; i++) {
            double km = distance(la, lo, lat[i], lon[i]);
            if (km < FAR && km / reach[i] < least) {
                least = km / reach[i];
                best = i;
            }
        }
        return best;
    }

    private int first(float la) {
        int a = 0;
        int b = lat.length;
        while (a < b) {
            int m = (a + b) >>> 1;
            if (lat[m] < la) {
                a = m + 1;
            } else {
                b = m;
            }
        }
        return a;
    }

    static double distance(double la1, double lo1, double la2, double lo2) {
        double x = Math.abs(lo1 - lo2);
        x = (x > 180 ? 360 - x : x) * Math.cos(Math.toRadians((la1 + la2) / 2));
        double y = la1 - la2;
        return 111.2 * Math.sqrt(x * x + y * y);
    }

    public String name(int town) {
        return names[town];
    }

    String stateOf(int town) {
        return states[state[town]];
    }

    String countryOf(int town) {
        return countries[stateCountry[state[town]]];
    }

    /** Whether any place has this name. */
    boolean known(String plain) {
        return towns.containsKey(plain) || areas.containsKey(plain);
    }

    /**
     * Whether a photo was taken in a place.
     *
     * @param plain a name, as {@link #plain} gives it
     * @param town  the town the photo was taken in, from {@link #at}, or -1
     */
    boolean in(String plain, float la, float lo, int town) {
        if (town < 0) {
            return false;
        }
        for (int i : towns.getOrDefault(plain, java.util.Collections.emptyList())) {
            if (i == town || distance(la, lo, lat[i], lon[i]) < reach[i]) {
                return true;
            }
        }
        for (int a : areas.getOrDefault(plain, java.util.Collections.emptyList())) {
            if (a >= 0 ? state[town] == a : stateCountry[state[town]] == -1 - a) {
                return true;
            }
        }
        return false;
    }
}
