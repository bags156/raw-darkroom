package io.github.bags156.rawdarkroom.search;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;

import io.github.bags156.rawdarkroom.Media;
import io.github.bags156.rawdarkroom.auto.Converter;
import io.github.bags156.rawdarkroom.auto.Scanner;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Gets photos ready for searching: looks at each one once, the newest first, and remembers its
 * fingerprint and place in a file of the app's own. Runs while the app is open, and goes on as a job
 * when it is closed before all are done.
 */
public final class Indexer extends JobService {

    private static final String TAG = "Darkroom";
    private static final int JOB = 1003;
    /** One photo per thread at a time. */
    private static final int THREADS =
            Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 2));
    private static final int SAVE_EVERY = 300;
    /** Size at which photos are looked at. Android keeps small copies of about this size. */
    private static final Size SMALL = new Size(384, 384);

    private static final Finder FINDER = new Finder();
    private static boolean loaded;
    private static Thread running;
    /** Something changed since the run started. */
    private static boolean again;
    private static volatile boolean stop;
    private static final AtomicInteger DONE = new AtomicInteger();
    /** Someone is looking, so a job that runs out of time does not matter. */
    private static volatile boolean watched;
    private static volatile int total;

    // ------------------------------------------------------------------------------ Asking

    /** Everything known about the photos so far. Reads a file the first time. */
    public static Finder finder(Context context) {
        synchronized (FINDER) {
            if (!loaded) {
                FINDER.load(file(context));
                loaded = true;
            }
        }
        return FINDER;
    }

    /** Photos that are ready, and all there are; equal when it is done. */
    public static int done() {
        return DONE.get();
    }

    public static int total() {
        return total;
    }

    public static synchronized boolean isRunning() {
        return running != null;
    }

    // ----------------------------------------------------------------------------- Running

    /** Looks for photos it does not know yet, unless it is at it already. */
    private static synchronized void start(Context context) {
        stop = false;
        if (running != null) {
            again = true;
            return;
        }
        final Context app = context.getApplicationContext();
        if (!Scanner.hasPhotoAccess(app)) {
            return;
        }
        running = new Thread(() -> {
            try {
                do {
                    synchronized (Indexer.class) {
                        again = false;
                    }
                    run(app);
                } while (more());
            } catch (RuntimeException | OutOfMemoryError e) {
                Log.w(TAG, "search: " + e);
                finish();
            }
        }, "indexer");
        running.start();
    }

    /** Whether to have another look; if not, it is over. */
    private static synchronized boolean more() {
        if (again && !stop) {
            return true;
        }
        running = null;
        return false;
    }

    private static synchronized void finish() {
        running = null;
    }

    private static File file(Context context) {
        return new File(context.getFilesDir(), "search.bin");
    }

    private static void run(final Context app) {
        final Finder finder = finder(app);
        final ContentResolver resolver = app.getContentResolver();
        List<Media.Item> photos = new ArrayList<>(Media.library(resolver, false));
        photos.addAll(Media.library(resolver, true));
        List<Long> ids = new ArrayList<>();
        final List<Media.Item> todo = new ArrayList<>();
        for (Media.Item p : photos) {
            ids.add(p.id);
            if (!finder.knows(p.id, p.changed)) {
                todo.add(p);
            }
        }
        total = photos.size();
        DONE.set(photos.size() - todo.size());
        boolean gone = !photos.isEmpty() && finder.keepOnly(ids);
        if (todo.isEmpty()) {
            if (gone) {
                save(app, finder);
            }
            return;
        }

        long start = SystemClock.elapsedRealtime();
        final AtomicInteger next = new AtomicInteger();
        final AtomicInteger ready = new AtomicInteger();
        Thread[] threads = new Thread[THREADS];
        for (int t = 0; t < THREADS; t++) {
            threads[t] = new Thread(() -> {
                // Behind whatever is on the screen, but not on the slowest cores only.
                Process.setThreadPriority(6);
                while (!stop) {
                    int i = next.getAndIncrement();
                    if (i >= todo.size()) {
                        return;
                    }
                    look(resolver, finder, todo.get(i));
                    DONE.incrementAndGet();
                    if (ready.incrementAndGet() % SAVE_EVERY == 0) {
                        save(app, finder);
                    }
                }
            }, "indexer-" + t);
            threads[t].start();
        }
        for (Thread t : threads) {
            try {
                t.join();
            } catch (InterruptedException e) {
                stop = true;
            }
        }
        save(app, finder);
        Log.i(TAG, "search: " + ready + " photos ready in "
                + (SystemClock.elapsedRealtime() - start) + " ms, " + finder.size() + " in all");
    }

    private static void look(ContentResolver resolver, Finder finder, Media.Item photo) {
        float[] mark = null;
        try {
            Bitmap b = resolver.loadThumbnail(photo.uri, SMALL, null);
            if (b.getConfig() != Bitmap.Config.ARGB_8888 || !b.isMutable()) {
                Bitmap c = b.copy(Bitmap.Config.ARGB_8888, true);
                b.recycle();
                b = c;
            }
            mark = Converter.mark(b);
            b.recycle();
        } catch (InterruptedException e) {
            return;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            // Cannot be read. It is remembered without a fingerprint, so as not to try again.
            Log.i(TAG, "search: cannot read " + photo.name + ": " + e);
        }
        float[] where = Media.location(resolver, photo.uri);
        finder.add(photo.id, photo.changed, mark, where == null ? Float.NaN : where[0],
                where == null ? Float.NaN : where[1]);
    }

    private static synchronized void save(Context app, Finder finder) {
        try {
            finder.save(file(app));
        } catch (IOException e) {
            Log.w(TAG, "search: " + e);
        }
    }

    // ---------------------------------------------------------------------- With the app closed

    /** The app is on the screen: looks for photos it does not know yet. */
    public static void open(Context context) {
        watched = true;
        start(context);
    }

    /** The app is gone from the screen: goes on as a job, if there is something left to do. */
    public static void closed(Context context) {
        watched = false;
        JobScheduler js = context.getSystemService(JobScheduler.class);
        if (js == null || !isRunning() || js.getPendingJob(JOB) != null) {
            return;
        }
        js.schedule(new JobInfo.Builder(JOB, new ComponentName(context, Indexer.class))
                .setRequiresBatteryNotLow(true)
                .setMinimumLatency(500)
                .build());
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        start(this);
        final Thread at;
        synchronized (Indexer.class) {
            at = running;
        }
        if (at == null) {
            return false;
        }
        new Thread(() -> {
            try {
                at.join();
            } catch (InterruptedException ignored) {
                // Stopped.
            }
            jobFinished(params, false);
        }, "indexer-job").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        // Out of time for now. What is ready is kept, and the rest comes later.
        stop = !watched;
        return !watched;
    }
}
