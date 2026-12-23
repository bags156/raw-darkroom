package io.github.bags156.rawdarkroom.photo;

/** A picture that is read in rows of packed ARGB, so a large one never has to be copied whole. */
public interface Picture {

    int width();

    int height();

    /** Reads {@code count} rows from row {@code y}. May be called from several threads at once. */
    void read(int y, int count, int[] argb);

    /** Receives finished rows, packed ARGB. May be called from several threads at once. */
    interface Sink {
        void rows(int[] argb, int y, int count);
    }
}
