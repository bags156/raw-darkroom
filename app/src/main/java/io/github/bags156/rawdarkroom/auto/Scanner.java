package io.github.bags156.rawdarkroom.auto;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;

import java.io.IOException;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/**
 * Finds camera photos added since automatic conversion was turned on and converts the ones not
 * handled yet, oldest first.
 *
 * <p>Handled photos are remembered by id, rather than by "everything below the newest id", so a
 * photo the camera finishes late (a night shot, say, while quicker shots land after it) is still
 * converted. A photo the camera is still writing, or changed in the last few seconds, is left for
 * a moment; the caller rescans shortly.
 */
public final class Scanner {

    /** How long a photo must be left alone by the camera before it is converted. */
    static final long SETTLE_MS = 8_000;
    /** Handled ids are remembered this long, which also bounds how far back a scan looks. */
    private static final long REMEMBER_S = 3L * 24 * 3600;

    private static final ReentrantLock LOCK = new ReentrantLock();

    private static final String CAMERA_FOLDER = "DCIM/Camera";

    /** What a scan found. */
    static final class Result {
        int converted;
        int failed;
        /** If above 0, scan again after this many milliseconds. */
        long retryInMs;
        boolean noPermission;
    }

    private Scanner() {
    }

    /** True if the app may read every photo (not just ones picked by hand). */
    public static boolean hasPhotoAccess(Context context) {
        String permission = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private static Uri images() {
        return MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
    }

    /**
     * Converts every settled camera photo not handled yet. Returns at once if another scan is
     * already running (asking to be retried).
     */
    static Result run(Context context, BooleanSupplier stopped) {
        Result result = new Result();
        if (!LOCK.tryLock()) {
            result.retryInMs = 15_000;
            return result;
        }
        try {
            scan(context, stopped, result);
        } finally {
            LOCK.unlock();
        }
        return result;
    }

    private static void scan(Context context, BooleanSupplier stopped, Result result) {
        AutoSettings.setLastRun(context, System.currentTimeMillis());
        if (!AutoSettings.isEnabled(context)) {
            return;
        }
        if (!hasPhotoAccess(context)) {
            result.noPermission = true;
            return;
        }
        long nowS = System.currentTimeMillis() / 1000L;
        long since = Math.max(AutoSettings.since(context), nowS - REMEMBER_S);
        Map<Long, Long> done = AutoSettings.done(context);
        // Forget ids older than the window; the window itself keeps them from coming back.
        boolean pruned = false;
        for (Iterator<Map.Entry<Long, Long>> it = done.entrySet().iterator(); it.hasNext(); ) {
            if (it.next().getValue() < since) {
                it.remove();
                pruned = true;
            }
        }
        if (pruned) {
            AutoSettings.setDone(context, done);
        }

        String[] columns = {
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.IS_PENDING,
            MediaStore.Images.Media.OWNER_PACKAGE_NAME,
            MediaStore.Images.Media.DATE_ADDED,
        };
        Bundle args = new Bundle();
        args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                MediaStore.Images.Media.DATE_ADDED + " >= ? AND "
                        + MediaStore.Images.Media.RELATIVE_PATH + " LIKE ? AND "
                        + MediaStore.Images.Media.MIME_TYPE
                        + " IN ('image/jpeg', 'image/heic', 'image/heif')");
        args.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                new String[] {Long.toString(since), CAMERA_FOLDER + "/%"});
        args.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                MediaStore.Images.Media._ID + " ASC");
        args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);

        ContentResolver resolver = context.getContentResolver();
        String self = context.getPackageName();
        float strength = AutoSettings.strength(context);
        try (Cursor c = resolver.query(images(), columns, args, null)) {
            if (c == null) {
                return;
            }
            while (c.moveToNext()) {
                if (stopped.getAsBoolean()) {
                    result.retryInMs = 5_000;
                    return;
                }
                long id = c.getLong(0);
                if (done.containsKey(id)) {
                    continue;
                }
                String name = c.getString(1);
                long modifiedMs = c.getLong(2) * 1000L;
                long taken = c.isNull(3) ? 0L : c.getLong(3);
                boolean pending = c.getInt(4) != 0;
                String owner = c.getString(5);
                long added = c.getLong(6);

                long age = System.currentTimeMillis() - modifiedMs;
                if (pending || age < SETTLE_MS) {
                    // The camera is still writing it: come back for it shortly.
                    long wait = pending ? SETTLE_MS : Math.max(1_000, SETTLE_MS - age + 500);
                    result.retryInMs = result.retryInMs == 0 ? wait : Math.min(result.retryInMs, wait);
                    continue;
                }
                if (!self.equals(owner)) {
                    Uri source = ContentUris.withAppendedId(images(), id);
                    String safeName = name == null || name.isEmpty() ? "photo_" + id + ".jpg" : name;
                    try {
                        Uri output = Converter.convert(resolver, source, safeName, taken,
                                strength, null);
                        AutoSettings.record(context, source, output, safeName);
                        result.converted++;
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        result.retryInMs = 5_000;
                        return;
                    } catch (IOException | RuntimeException | OutOfMemoryError e) {
                        // Skip this photo rather than retry it forever, but say why.
                        result.failed++;
                        String why = e instanceof OutOfMemoryError ? "not enough memory"
                                : (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                        AutoSettings.setLastError(context, safeName + ": " + why);
                    }
                }
                done.put(id, added);
                AutoSettings.setDone(context, done);
            }
        } catch (RuntimeException e) {
            AutoSettings.setLastError(context, "could not read the camera folder: " + e.getMessage());
            result.retryInMs = 60_000;
        }
    }
}
