package io.github.bags156.rawdarkroom.ui;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import io.github.bags156.rawdarkroom.auto.Converter;
import io.github.bags156.rawdarkroom.photo.Retoucher;

import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Shows what a strength does to a photo while the slider moves: at once by fading between the
 * original and the last edit, and a moment later as the edit itself. For the main thread, except
 * {@link #prepare}.
 */
public final class Preview {

    /** A photo with its plan, ready to be shown at any strength. */
    public static final class Prepared {
        final Bitmap before;
        /** The same photo, never on the screen, to edit from. */
        final Bitmap raw;
        /** The first edit, and what it was made with. */
        final Bitmap after;
        final int percent;
        public final Retoucher.Plan plan;

        private Prepared(Bitmap before, Bitmap raw, Bitmap after, int percent, Retoucher.Plan plan) {
            this.before = before;
            this.raw = raw;
            this.after = after;
            this.percent = percent;
            this.plan = plan;
        }
    }

    private final CompareView view;
    private final Executor work;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Prepared photo;
    private Bitmap shown;
    private Bitmap spare;
    /** What the edit on the screen was made with, and what the slider asks for, in percent. */
    private int made;
    private int wanted;
    private boolean busy;

    /** @param work a thread to edit on */
    public Preview(CompareView view, Executor work) {
        this.view = view;
        this.work = work;
    }

    /**
     * Studies and edits a photo. Not on the main thread.
     *
     * @param photo   may already be on the screen
     * @param percent strength
     */
    public static Prepared prepare(Bitmap photo, int percent)
            throws IOException, InterruptedException {
        Bitmap raw = copy(photo);
        Retoucher.Plan plan = Converter.study(raw);
        Bitmap after = copy(raw);
        int p = Math.max(1, percent);
        Converter.render(plan, p / 100f, raw, after);
        return new Prepared(photo, raw, after, p, plan);
    }

    private static Bitmap copy(Bitmap b) throws IOException {
        Bitmap c = b.copy(Bitmap.Config.ARGB_8888, true);
        if (c == null) {
            throw new IOException("not enough memory");
        }
        return c;
    }

    /** Shows a photo at a strength, in percent. */
    public void show(Prepared photo, int percent) {
        this.photo = photo;
        shown = photo.after;
        spare = null;
        made = photo.percent;
        view.setImages(photo.before, shown);
        set(percent);
    }

    /** Leaves the view alone from now on. */
    public void clear() {
        photo = null;
    }

    /** Changes the strength, in percent. */
    public void set(int percent) {
        wanted = percent;
        if (photo == null) {
            return;
        }
        view.setMix(wanted / (float) made);
        if (!busy && wanted > 0 && wanted != made) {
            edit();
        }
    }

    private void edit() {
        final Prepared p = photo;
        final Bitmap into = spare;
        final int percent = wanted;
        busy = true;
        try {
            work.execute(() -> {
                Bitmap done = null;
                try {
                    done = into != null ? into : copy(p.raw);
                    Converter.render(p.plan, percent / 100f, p.raw, done);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    done = null;
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    done = null; // The faded picture stays, which is close.
                }
                final Bitmap b = done;
                ui.post(() -> {
                    busy = false;
                    if (photo == null) {
                        return;
                    }
                    if (photo == p && b != null) {
                        spare = shown;
                        shown = b;
                        made = percent;
                        view.setImages(p.before, shown);
                    }
                    if (photo != p || b != null) {
                        set(wanted);
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            busy = false; // The screen is closing.
        }
    }
}
