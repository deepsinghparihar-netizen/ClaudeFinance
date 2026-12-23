package org.claudetorrent;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Continues unfinished downloads after the phone restarts, when that setting is on. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
        if (!c.getSharedPreferences("engine", Context.MODE_PRIVATE).getBoolean("bootResume", true)) return;
        // Building the engine loads the list and starts whatever was running, with its foreground service.
        Engine.get(c.getApplicationContext());
    }
}
