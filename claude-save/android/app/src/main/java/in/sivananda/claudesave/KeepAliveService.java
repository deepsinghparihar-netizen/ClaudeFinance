package in.sivananda.claudesave;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/** Keeps the app running while a save is being filed, so jumping back to Instagram does not stop it. */
public class KeepAliveService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("work", "Filing saves", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "work")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Claude Save")
                .setContentText("Filing your save")
                .setOngoing(true)
                .build();
        try {
            startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (Exception e) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
