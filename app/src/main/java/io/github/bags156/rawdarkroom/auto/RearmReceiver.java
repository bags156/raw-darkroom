package io.github.bags156.rawdarkroom.auto;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Re-arms automatic conversion after a reboot or an app update, both of which clear scheduled
 * jobs that watch for new photos.
 */
public class RearmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            AutoConvert.arm(context);
        }
    }
}
