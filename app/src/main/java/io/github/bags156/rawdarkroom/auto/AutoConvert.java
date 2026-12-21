package io.github.bags156.rawdarkroom.auto;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.PowerManager;
import android.provider.MediaStore;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The background side of automatic conversion, built on Android's JobScheduler (no notification,
 * no always-running service).
 *
 * <p>Two jobs: a <em>watch</em> job that Android starts whenever the photo library changes, and a
 * one-off <em>sweep</em> that rescans a few seconds later (for photos the camera was still
 * finishing, and as a safety net). A watch job is used up when it runs, so it is armed again
 * after every run, at boot and when the app is updated.
 */
public class AutoConvert extends JobService {

    private static final int JOB_WATCH = 1001;
    private static final int JOB_SWEEP = 1002;

    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "auto-convert");
        t.setDaemon(true);
        return t;
    });

    /** Stop flags of the jobs this service is running, by job id. */
    private final Map<Integer, AtomicBoolean> running = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------------------ Control

    /** Turns automatic conversion on: photos taken from now on are converted. */
    public static void enable(Context context) {
        if (!AutoSettings.isEnabled(context)) {
            AutoSettings.setSince(context, System.currentTimeMillis() / 1000L - 2L);
        }
        AutoSettings.setEnabled(context, true);
        AutoSettings.setLastError(context, null);
        arm(context);
    }

    public static void disable(Context context) {
        AutoSettings.setEnabled(context, false);
        JobScheduler js = context.getSystemService(JobScheduler.class);
        if (js != null) {
            js.cancel(JOB_WATCH);
            js.cancel(JOB_SWEEP);
        }
    }

    /** Arms the watch job (if enabled) and asks for a sweep soon, to catch anything missed. */
    public static void arm(Context context) {
        if (!AutoSettings.isEnabled(context)) {
            return;
        }
        JobScheduler js = context.getSystemService(JobScheduler.class);
        if (js == null) {
            return;
        }
        // Rescheduling a job that is running would stop it, so leave existing ones alone.
        if (js.getPendingJob(JOB_WATCH) == null) {
            scheduleWatch(context);
        }
        if (js.getPendingJob(JOB_SWEEP) == null) {
            scheduleSweep(context, 3_000);
        }
    }

    /**
     * True if Android may hold the job back for hours. Apps that are not opened every day fall
     * into lower standby buckets; letting the app run unrestricted in the background avoids that.
     */
    public static boolean isRestricted(Context context) {
        PowerManager pm = context.getSystemService(PowerManager.class);
        return pm != null && !pm.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    private static void scheduleWatch(Context context) {
        JobScheduler js = context.getSystemService(JobScheduler.class);
        if (js == null) {
            return;
        }
        JobInfo job = new JobInfo.Builder(JOB_WATCH, new ComponentName(context, AutoConvert.class))
                .addTriggerContentUri(new JobInfo.TriggerContentUri(
                        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                        JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
                .setTriggerContentUpdateDelay(1_000)
                .setTriggerContentMaxDelay(4_000)
                .build();
        js.schedule(job);
    }

    private static void scheduleSweep(Context context, long delayMs) {
        JobScheduler js = context.getSystemService(JobScheduler.class);
        if (js == null) {
            return;
        }
        JobInfo job = new JobInfo.Builder(JOB_SWEEP, new ComponentName(context, AutoConvert.class))
                .setMinimumLatency(delayMs)
                .setOverrideDeadline(delayMs + 30_000)
                .build();
        js.schedule(job);
    }

    // ---------------------------------------------------------------------------- JobService

    @Override
    public boolean onStartJob(final JobParameters params) {
        if (!AutoSettings.isEnabled(this)) {
            return false;
        }
        final AtomicBoolean stopped = new AtomicBoolean();
        running.put(params.getJobId(), stopped);
        final Context app = getApplicationContext();
        final boolean watch = params.getJobId() == JOB_WATCH;
        WORK.execute(() -> {
            Scanner.Result result = Scanner.run(app, stopped::get);
            running.remove(params.getJobId(), stopped);
            jobFinished(params, false);
            if (stopped.get() || !AutoSettings.isEnabled(app)) {
                return;
            }
            if (watch) {
                // The watch job is used up once it runs; arm it for the next photo.
                scheduleWatch(app);
            }
            if (result.retryInMs > 0) {
                scheduleSweep(app, result.retryInMs);
            } else if (result.converted > 0 && watch) {
                // A burst of shots can land while one is being converted: look once more.
                scheduleSweep(app, Scanner.SETTLE_MS);
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        AtomicBoolean stopped = running.get(params.getJobId());
        if (stopped != null) {
            stopped.set(true);
        }
        // Ask to be run again: the scan resumes from its checkpoint.
        return true;
    }
}
