package io.github.bags156.rawdarkroom.search;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.bags156.rawdarkroom.photo.Words;

/**
 * Finds photos by what is in them, where they were taken and when. Knows a fingerprint and a place
 * for each photo; {@link Indexer} collects them. Thread-safe.
 */
public final class Finder {

    private static final int MAGIC = 0x52444632; // "RDF2"
    private static final int MARK = 512;

    /** Below this, the best photo does not really fit the words. */
    private static final float SURE = 0.1f;
    /** How well the others have to fit, compared with the best. */
    private static final float PART = 0.6f;
    /** The first few are shown even if they fit less well: looking at them costs nothing. */
    private static final int FEW = 12;
    private static final float PART_OF_FEW = 0.42f;

    /** A photo to choose from. */
    public interface Photo {
        long id();

        /** When it was taken, in milliseconds. */
        long taken();

        /** Name of its folder. */
        String folder();
    }

    /** What a search came up with. */
    public static final class Result<P extends Photo> {
        /** The best match first, or the newest if the search was for a place or a date alone. */
        public final List<P> photos = new ArrayList<>();
        /** False if nothing really fits, and these only come closest. */
        public boolean sure = true;
        /** True if the photos are sorted by how well they fit. */
        public boolean ranked;
        /** The place or the date searched for, as typed, or null. */
        public String place;
        public String date;
    }

    private static final class Entry {
        /** When the photo was changed last. */
        long changed;
        /** Its fingerprint in 8-bit steps, or null if it could not be read. */
        byte[] mark;
        float length;
        float lat = Float.NaN;
        float lon = Float.NaN;
        int town = -2;
        int day = Integer.MIN_VALUE;
    }

    private final Map<Long, Entry> entries = new HashMap<>();
    /** Fingerprints of what was searched for before. */
    private final Map<String, float[]> asked = new LinkedHashMap<String, float[]>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, float[]> e) {
            return size() > 200;
        }
    };

    // ----------------------------------------------------------------------------- Knowing

    public synchronized int size() {
        return entries.size();
    }

    public synchronized boolean knows(long id, long changed) {
        Entry e = entries.get(id);
        return e != null && e.changed == changed;
    }

    /**
     * @param mark the photo's fingerprint, or null if it cannot be read
     * @param lat  where it was taken, or NaN
     * @param day  the day it says it was taken, counted from 1970, or {@link Integer#MIN_VALUE}
     */
    public synchronized void add(long id, long changed, float[] mark, float lat, float lon,
            int day) {
        Entry e = new Entry();
        e.changed = changed;
        if (mark != null) {
            float most = 1e-9f;
            for (float v : mark) {
                most = Math.max(most, Math.abs(v));
            }
            e.mark = new byte[MARK];
            for (int i = 0; i < MARK; i++) {
                e.mark[i] = (byte) Math.round(mark[i] * 127f / most);
            }
            e.length = length(e.mark);
        }
        e.lat = lat;
        e.lon = lon;
        e.day = day;
        entries.put(id, e);
    }

    /** Forgets photos that are gone. */
    public synchronized boolean keepOnly(Collection<Long> ids) {
        return entries.keySet().retainAll(new HashSet<>(ids));
    }

    private static float length(byte[] mark) {
        long sum = 0;
        for (byte b : mark) {
            sum += b * b;
        }
        return (float) Math.sqrt(Math.max(1, sum));
    }

    public synchronized void load(File file) {
        try (DataInputStream d = new DataInputStream(
                new BufferedInputStream(new FileInputStream(file), 1 << 16))) {
            if (d.readInt() != MAGIC) {
                return;
            }
            int n = d.readInt();
            for (int i = 0; i < n; i++) {
                long id = d.readLong();
                Entry e = new Entry();
                e.changed = d.readLong();
                e.lat = d.readFloat();
                e.lon = d.readFloat();
                e.day = d.readInt();
                if (d.readBoolean()) {
                    e.mark = new byte[MARK];
                    d.readFully(e.mark);
                    e.length = length(e.mark);
                }
                entries.put(id, e);
            }
        } catch (EOFException e) {
            entries.clear(); // Cut short. It is collected again.
        } catch (IOException ignored) {
            // Nothing saved yet.
        }
    }

    public void save(File file) throws IOException {
        List<Map.Entry<Long, Entry>> all;
        synchronized (this) {
            all = new ArrayList<>(entries.size());
            for (Map.Entry<Long, Entry> e : entries.entrySet()) {
                all.add(new java.util.AbstractMap.SimpleEntry<>(e.getKey(), e.getValue()));
            }
        }
        File next = new File(file.getPath() + ".new");
        try (DataOutputStream d = new DataOutputStream(
                new BufferedOutputStream(new FileOutputStream(next), 1 << 16))) {
            d.writeInt(MAGIC);
            d.writeInt(all.size());
            for (Map.Entry<Long, Entry> p : all) {
                Entry e = p.getValue();
                d.writeLong(p.getKey());
                d.writeLong(e.changed);
                d.writeFloat(e.lat);
                d.writeFloat(e.lon);
                d.writeInt(e.day);
                d.writeBoolean(e.mark != null);
                if (e.mark != null) {
                    d.write(e.mark);
                }
            }
        }
        if (!next.renameTo(file)) {
            throw new IOException("could not save the search index");
        }
    }

    // --------------------------------------------------------------------------- Searching

    /** Words that say nothing about a photo at the start of a search. */
    private static final Set<String> OPENING = new HashSet<>(Arrays.asList("show", "me", "find",
            "my", "all", "photos", "photo", "pictures", "picture", "pics", "pic", "images", "image",
            "shots", "of", "the", "a", "an", "from", "in", "at", "with", "near", "around", "taken"));
    private static final Set<String> CLOSING = new HashSet<>(Arrays.asList("photos", "photo",
            "pictures", "picture", "pics", "pic", "images", "image", "in", "at", "from", "of", "the",
            "on", "near", "around", "with", "and", "taken"));

    /**
     * Searches.
     *
     * @param photos what to choose from, the newest first
     */
    public <P extends Photo> Result<P> find(String text, List<P> photos, LocalDate today)
            throws IOException {
        Result<P> result = new Result<>();
        List<String> words = When.words(text);
        List<P> left = new ArrayList<>(photos);
        folder(words, left);
        strip(words);
        if (words.isEmpty()) {
            result.photos.addAll(left);
            return result;
        }

        When when = When.find(words, today);
        if (when != null) {
            result.date = when.said;
            ZoneId zone = ZoneId.systemDefault();
            left.removeIf(p -> {
                Entry e = entry(p.id());
                return !when.has(e != null && e.day != Integer.MIN_VALUE ? LocalDate.ofEpochDay(e.day)
                        : Instant.ofEpochMilli(p.taken()).atZone(zone).toLocalDate());
            });
        }
        place(words, left, result);
        strip(words);
        if (words.isEmpty()) {
            result.photos.addAll(left);
            return result;
        }
        rank(String.join(" ", words), left, result);
        return result;
    }

    private static void strip(List<String> words) {
        while (!words.isEmpty() && OPENING.contains(words.get(0))) {
            words.remove(0);
        }
        while (!words.isEmpty() && CLOSING.contains(words.get(words.size() - 1))) {
            words.remove(words.size() - 1);
        }
    }

    /** "whatsapp images", "download": photos in a folder of that name, if that is all of the search. */
    private static <P extends Photo> void folder(List<String> words, List<P> left) {
        String name = String.join(" ", words);
        if (name.length() < 4) {
            return;
        }
        List<P> found = new ArrayList<>();
        for (P p : left) {
            if (p.folder() != null && Places.plain(p.folder()).equals(name)) {
                found.add(p);
            }
        }
        // "camera" means the thing, when nearly all photos are in a folder of that name.
        if (!found.isEmpty() && found.size() * 2 < left.size()) {
            words.clear();
            left.clear();
            left.addAll(found);
        }
    }

    /** Looks for the longest name of a place where some of the photos were taken. */
    private <P extends Photo> void place(List<String> words, List<P> left, Result<P> result)
            throws IOException {
        Places places = null;
        for (int n = Math.min(4, words.size()); n > 0; n--) {
            for (int i = 0; i + n <= words.size(); i++) {
                String name = Places.plain(String.join(" ", words.subList(i, i + n)));
                if (name.length() < 2) {
                    continue;
                }
                places = places == null ? Places.get() : places;
                if (!places.known(name)) {
                    continue;
                }
                List<P> there = new ArrayList<>();
                for (P p : left) {
                    Entry e = entry(p.id());
                    if (e != null && places.in(name, e.lat, e.lon, town(e, places))) {
                        there.add(p);
                    }
                }
                if (there.isEmpty()) {
                    continue;
                }
                result.place = String.join(" ", words.subList(i, i + n));
                for (int k = 0; k < n; k++) {
                    words.remove(i);
                }
                // "bentonville arkansas": the state adds nothing to the town.
                if (!words.isEmpty()) {
                    List<P> also = there;
                    Result<P> more = new Result<>();
                    place(words, also, more);
                    there = also;
                }
                left.clear();
                left.addAll(there);
                return;
            }
        }
    }

    private synchronized Entry entry(long id) {
        return entries.get(id);
    }

    private static int town(Entry e, Places places) {
        if (e.town == -2) {
            e.town = places.at(e.lat, e.lon);
        }
        return e.town;
    }

    private float[] ask(String words) throws IOException {
        synchronized (asked) {
            float[] v = asked.get(words);
            if (v == null) {
                String what = words;
                for (String[] t : THINGS) {
                    what = t[0].equalsIgnoreCase(words) ? t[1] : what;
                }
                v = Words.get().search(what);
                asked.put(words, v);
            }
            return v;
        }
    }

    private <P extends Photo> float[] fit(float[] ask, List<P> photos) {
        float[] fit = new float[photos.size()];
        for (int i = 0; i < fit.length; i++) {
            Entry e = entry(photos.get(i).id());
            if (e == null || e.mark == null) {
                fit[i] = -1f;
                continue;
            }
            float s = 0f;
            for (int k = 0; k < MARK; k++) {
                s += ask[k] * e.mark[k];
            }
            fit[i] = s / e.length;
        }
        return fit;
    }

    private <P extends Photo> void rank(String words, List<P> photos, Result<P> result)
            throws IOException {
        final float[] fit = fit(ask(words), photos);
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < fit.length; i++) {
            if (fit[i] > -1f) {
                order.add(i);
            }
        }
        order.sort((a, b) -> Float.compare(fit[b], fit[a]));
        result.ranked = true;
        float top = order.isEmpty() ? -1f : fit[order.get(0)];
        result.sure = top >= SURE;
        for (int i : order) {
            int n = result.photos.size();
            if (result.sure ? fit[i] < top * (n < FEW ? PART_OF_FEW : PART) : n >= FEW) {
                break;
            }
            result.photos.add(photos.get(i));
        }
    }

    // ------------------------------------------------------------------------- Suggestions

    /** What to show, and what to ask for. */
    private static final String[][] THINGS = {{"Dogs", "dog"}, {"Cats", "cat"},
            {"People", "people"}, {"Babies", "baby"}, {"Selfies", "selfie"}, {"Food", "food"},
            {"Coffee", "cup of coffee"}, {"Flowers", "flowers"}, {"Cars", "car"}, {"Snow", "snow"},
            {"Beach", "beach"}, {"Mountains", "mountains"}, {"Lakes", "lake"}, {"Sunsets", "sunset"},
            {"City", "city buildings"}, {"Night", "city at night"}, {"Trees", "trees"},
            {"Christmas lights", "christmas lights"}, {"Documents", "document with text"},
            {"Screens", "computer screen"}, {"Birds", "bird"}, {"Rooms", "living room"},
            {"Sports", "people playing sports"}, {"Concerts", "concert"}, {"Bikes", "bicycle"}};
    private static final float CLEARLY = 0.21f;

    /** Searches that find something among these photos, those that find most first. */
    public <P extends Photo> List<String> suggestions(List<P> photos, int most) throws IOException {
        Map<String, Integer> places = new HashMap<>();
        Places list = null;
        for (P p : photos) {
            Entry e = entry(p.id());
            if (e != null && !Float.isNaN(e.lat)) {
                list = list == null ? Places.get() : list;
                int town = town(e, list);
                if (town >= 0) {
                    places.merge(list.name(town), 1, Integer::sum);
                }
            }
        }
        int least = photos.size() < 100 ? 1 : 3;
        List<String> out = largest(places, least, 3);
        // Each photo speaks for the thing it shows most clearly.
        float[] clearest = new float[photos.size()];
        String[] shows = new String[photos.size()];
        Arrays.fill(clearest, CLEARLY);
        for (String[] t : THINGS) {
            float[] fit = fit(ask(t[0].toLowerCase(java.util.Locale.ROOT)), photos);
            for (int i = 0; i < fit.length; i++) {
                if (fit[i] >= clearest[i]) {
                    clearest[i] = fit[i];
                    shows[i] = t[0];
                }
            }
        }
        Map<String, Integer> things = new HashMap<>();
        for (String s : shows) {
            if (s != null) {
                things.merge(s, 1, Integer::sum);
            }
        }
        out.addAll(largest(things, least, most - out.size()));
        return out;
    }

    private static List<String> largest(Map<String, Integer> counts, int least, int most) {
        List<String> names = new ArrayList<>(counts.keySet());
        names.removeIf(n -> counts.get(n) < least);
        names.sort((a, b) -> counts.get(a).equals(counts.get(b)) ? a.compareTo(b)
                : counts.get(b) - counts.get(a));
        return new ArrayList<>(names.subList(0, Math.min(most, names.size())));
    }
}
