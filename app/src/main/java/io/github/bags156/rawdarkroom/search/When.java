package io.github.bags156.rawdarkroom.search;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** The dates in a search: "december 2025", "last summer", "yesterday", "july 4". */
final class When {

    /** First and last day, or null. */
    LocalDate from;
    LocalDate to;
    /** The same part of every year, if no year was given: months 1..12, or 0. */
    private int firstMonth;
    private int lastMonth;
    private int day;
    /** The date as it was typed. */
    String said = "";

    private When() {
    }

    boolean has(LocalDate d) {
        if (from != null) {
            return !d.isBefore(from) && !d.isAfter(to);
        }
        int m = d.getMonthValue();
        boolean fits = firstMonth <= lastMonth ? m >= firstMonth && m <= lastMonth
                : m >= firstMonth || m <= lastMonth;
        return fits && (day == 0 || d.getDayOfMonth() == day);
    }

    private static final List<String> SMALL = Arrays.asList("in", "on", "from", "of", "at", "the",
            "during", "since", "taken", "for");

    /**
     * Takes the dates out of a search.
     *
     * @param words the search, word by word; what belongs to a date is removed
     * @return the dates, or null if there are none
     */
    static When find(List<String> words, LocalDate today) {
        for (int i = 0; i < words.size(); i++) {
            for (int n = Math.min(4, words.size() - i); n > 0; n--) {
                When w = read(words.subList(i, i + n), today);
                if (w != null) {
                    w.said = String.join(" ", words.subList(i, i + n));
                    int at = i;
                    for (int k = 0; k < n; k++) {
                        words.remove(at);
                    }
                    while (at > 0 && SMALL.contains(words.get(at - 1))) {
                        words.remove(--at);
                    }
                    return w;
                }
            }
        }
        return null;
    }

    private static When read(List<String> w, LocalDate today) {
        String all = String.join(" ", w);
        switch (all) {
            case "today":
                return range(today, today);
            case "yesterday":
                return range(today.minusDays(1), today.minusDays(1));
            case "this week":
                return range(today.with(DayOfWeek.MONDAY), today);
            case "last week":
                return range(today.with(DayOfWeek.MONDAY).minusDays(7),
                        today.with(DayOfWeek.MONDAY).minusDays(1));
            case "last weekend":
            case "this weekend": {
                LocalDate saturday = today.with(DayOfWeek.SATURDAY);
                if (saturday.isAfter(today)) {
                    saturday = saturday.minusDays(7);
                }
                return range(saturday, saturday.plusDays(1));
            }
            case "this month":
                return range(today.withDayOfMonth(1), today);
            case "last month":
                return range(today.withDayOfMonth(1).minusMonths(1),
                        today.withDayOfMonth(1).minusDays(1));
            case "this year":
                return range(today.withDayOfYear(1), today);
            case "last year":
                return range(today.withDayOfYear(1).minusYears(1),
                        today.withDayOfYear(1).minusDays(1));
            default:
        }
        // "last december", "this summer", "summer 2024", "last winter"
        if (w.size() == 2 && (w.get(0).equals("last") || w.get(0).equals("this"))) {
            int[] part = part(w.get(1));
            if (part == null) {
                return null;
            }
            When r = part(part, today.getYear(), 0);
            if (r.from.isAfter(today) || w.get(0).equals("last") && !r.to.isBefore(today)) {
                r = part(part, today.getYear() - 1, 0);
            }
            return r;
        }
        int year = 0;
        int day = 0;
        int[] part = null;
        for (int i = 0; i < w.size(); i++) {
            String s = w.get(i);
            int[] p = part(s);
            if (p != null && part == null) {
                part = p;
            } else if (s.matches("(19|20)\\d\\d") && year == 0) {
                year = Integer.parseInt(s);
            } else if (s.matches("[1-3]?\\d(st|nd|rd|th)?") && day == 0 && w.size() > 1) {
                day = Integer.parseInt(s.replaceAll("\\D", ""));
                if (day < 1 || day > 31) {
                    return null;
                }
            } else {
                return null;
            }
        }
        if (part == null) {
            return year == 0 || day != 0 ? null
                    : range(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
        }
        if (day != 0 && part[0] != part[1]) {
            return null;
        }
        if (year != 0) {
            return day != 0 && day > LocalDate.of(year, part[0], 1).lengthOfMonth() ? null
                    : part(part, year, day);
        }
        When r = new When();
        r.firstMonth = part[0];
        r.lastMonth = part[1];
        r.day = day;
        return r;
    }

    private static When part(int[] part, int year, int day) {
        if (day != 0) {
            LocalDate d = LocalDate.of(year, part[0], day);
            return range(d, d);
        }
        LocalDate first = LocalDate.of(year, part[0], 1);
        LocalDate last = LocalDate.of(part[1] < part[0] ? year + 1 : year, part[1], 1);
        return range(first, last.withDayOfMonth(last.lengthOfMonth()));
    }

    private static When range(LocalDate from, LocalDate to) {
        When w = new When();
        w.from = from;
        w.to = to;
        return w;
    }

    /** First and last month of a month or a season, or null. */
    private static int[] part(String s) {
        switch (s) {
            case "spring":
                return new int[] {3, 5};
            case "summer":
                return new int[] {6, 8};
            case "autumn":
            case "fall":
                return new int[] {9, 11};
            case "winter":
                return new int[] {12, 2};
            default:
        }
        if (s.length() < 3) {
            return null;
        }
        for (Month m : Month.values()) {
            String name = m.name().toLowerCase(Locale.ROOT);
            if (name.equals(s) || s.length() == 3 && name.startsWith(s)
                    || s.equals("sept") && m == Month.SEPTEMBER) {
                return new int[] {m.getValue(), m.getValue()};
            }
        }
        return null;
    }

    static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        for (String s : text.toLowerCase(Locale.ROOT).trim().split("[\\s,;:!?\"()]+")) {
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }
}
