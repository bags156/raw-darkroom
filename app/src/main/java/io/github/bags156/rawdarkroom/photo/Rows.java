package io.github.bags156.rawdarkroom.photo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/** Spreads work over image rows across threads. */
public final class Rows {

    /** Handles rows {@code from} (inclusive) to {@code to} (exclusive). */
    public interface Body {
        void run(int from, int to);
    }

    private final ExecutorService pool;
    private final int threads;

    /** @param pool threads to use, or null to do everything on the calling thread */
    public Rows(ExecutorService pool, int threads) {
        this.pool = pool;
        this.threads = pool == null ? 1 : Math.max(1, threads);
    }

    /** Runs {@code body} over 0..count in bands of {@code band}; returns when all are done. */
    public void each(final int count, final int band, final Body body) throws InterruptedException {
        if (threads == 1) {
            for (int y = 0; y < count; y += band) {
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                body.run(y, Math.min(count, y + band));
            }
            return;
        }
        final AtomicInteger next = new AtomicInteger();
        List<Callable<Void>> jobs = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            jobs.add(() -> {
                while (true) {
                    int y = next.getAndAdd(band);
                    if (y >= count) {
                        return null;
                    }
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException();
                    }
                    body.run(y, Math.min(count, y + band));
                }
            });
        }
        for (Future<Void> f : pool.invokeAll(jobs)) {
            try {
                f.get();
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Error) {
                    throw (Error) cause;
                }
                if (cause instanceof InterruptedException) {
                    throw (InterruptedException) cause;
                }
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                throw new RuntimeException(cause);
            }
        }
    }
}
