package io.github.bags156.rawdarkroom.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Applies a {@link Lut3D} to a bitmap's raw pixel memory: RGBA bytes, one row every
 * {@code rowBytes}, as {@code Bitmap.copyPixelsToBuffer} writes an ARGB_8888 bitmap.
 *
 * <p>Works on the whole buffer from its first byte, whatever the buffer's position. (Copying
 * pixels into a buffer leaves its position at the end; reading on from there sees nothing.)
 */
public final class RgbaPixels {

    /** Rows per work item: about half a megapixel. */
    private static final int BAND_PIXELS = 1 << 19;

    private RgbaPixels() {
    }

    /**
     * @param pool    threads to spread the rows over, or null to work on the calling thread
     * @param threads how many workers to use from {@code pool}
     */
    public static void apply(ByteBuffer pixels, int rowBytes, int width, int height,
            final Lut3D lut, ExecutorService pool, int threads) throws InterruptedException {
        if (rowBytes % 4 != 0 || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("not RGBA_8888 rows");
        }
        final int stride = rowBytes / 4;
        final int w = Math.min(width, stride);
        final int h = height;
        ByteBuffer whole = pixels.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        whole.clear();
        final IntBuffer ints = whole.asIntBuffer();
        if ((long) stride * h > ints.capacity()) {
            throw new IllegalArgumentException("pixel buffer too small: " + ints.capacity()
                    + " pixels for " + stride + "x" + h);
        }
        final int bandRows = Math.max(1, Math.min(h, BAND_PIXELS / Math.max(1, stride)));
        final AtomicInteger nextRow = new AtomicInteger();
        Callable<Void> worker = () -> {
            IntBuffer view = ints.duplicate();
            int[] band = new int[stride * bandRows];
            while (true) {
                int y = nextRow.getAndAdd(bandRows);
                if (y >= h) {
                    return null;
                }
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException();
                }
                int rows = Math.min(bandRows, h - y);
                int count = stride * rows;
                view.position(y * stride);
                view.get(band, 0, count);
                for (int r = 0; r < rows; r++) {
                    lut.applyRgba(band, r * stride, w);
                }
                view.position(y * stride);
                view.put(band, 0, count);
            }
        };

        if (pool == null || threads <= 1) {
            try {
                worker.call();
            } catch (InterruptedException | RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            return;
        }
        List<Callable<Void>> jobs = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            jobs.add(worker);
        }
        for (Future<Void> f : pool.invokeAll(jobs)) {
            try {
                f.get();
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof OutOfMemoryError) {
                    throw (OutOfMemoryError) cause;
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
