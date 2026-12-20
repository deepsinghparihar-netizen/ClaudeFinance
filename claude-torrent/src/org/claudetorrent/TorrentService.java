package org.claudetorrent;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Keeps downloads alive in the background. Shows one notification with the total speed and the
 * number of active downloads, holds a partial wake lock while anything is active, and stops
 * itself when nothing is left to do.
 */
public final class TorrentService extends Service {
    static final String PAUSE_ALL = "org.claudetorrent.PAUSE_ALL";
    private static final int ID = 1;

    private Engine engine;
    private PowerManager.WakeLock wake;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String shown = "";
    private int idleTicks;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            engine.schedule();
            if (!engine.anyWanted()) {
                // A short grace period, so a finishing download can report before the service goes.
                if (++idleTicks >= 3) {
                    stopNow();
                    return;
                }
            } else {
                idleTicks = 0;
            }
            boolean active = engine.activeCount() > 0;
            if (active && !wake.isHeld()) wake.acquire();
            if (!active && wake.isHeld()) wake.release();
            String text = text();
            if (!text.equals(shown)) {
                shown = text;
                getSystemService(NotificationManager.class).notify(ID, build(text));
            }
            handler.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        engine = Engine.get(this);
        engine.serviceRunning = true;
        engine.channels();
        wake = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "claudetorrent:downloads");
        wake.setReferenceCounted(false);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        shown = text();
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                startForeground(ID, build(shown), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(ID, build(shown));
            }
        } catch (Throwable e) {
            stopNow();
            return START_NOT_STICKY;
        }
        if (intent != null && PAUSE_ALL.equals(intent.getAction())) engine.pauseAll();
        handler.removeCallbacks(tick);
        handler.post(tick);
        return START_STICKY;
    }

    private String text() {
        int active = engine.activeCount();
        if (active == 0) return "Waiting";
        return active + " active, " + Tokens.size(engine.totalSpeed()) + "/s";
    }

    private Notification build(String text) {
        PendingIntent pause = PendingIntent.getService(this, 1, new Intent(this, TorrentService.class).setAction(PAUSE_ALL),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, Engine.CH_PROGRESS)
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(Tokens.CLAY)
                .setContentTitle("Claude Torrent")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(engine.openApp())
                .addAction(new Notification.Action.Builder(null, "Pause all", pause).build())
                .build();
    }

    private void stopNow() {
        handler.removeCallbacks(tick);
        if (wake != null && wake.isHeld()) wake.release();
        engine.serviceRunning = false;
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(tick);
        if (wake != null && wake.isHeld()) wake.release();
        engine.serviceRunning = false;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
