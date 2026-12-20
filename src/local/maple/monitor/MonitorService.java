package local.maple.monitor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

/** 只有在可见页面手动开启后才运行；系统回收、过期通知均不能启动新一轮。 */
public final class MonitorService extends Service {
    private static final String CHANNEL = "local_monitor";
    private static final int NOTIFICATION_ID = 1;
    private static final String START = "local.maple.monitor.START";
    private static final String STOP = "local.maple.monitor.STOP";
    private static final String ROUND = "round";
    private final Handler main = new Handler(Looper.getMainLooper());
    private Session session;
    private long owner;

    static void launch(Context context, Session session) {
        long token = session.prepareStart();
        if (token == 0) return;
        Intent intent = new Intent(context, MonitorService.class).setAction(START).putExtra(ROUND, token);
        try {
            if (context.startForegroundService(intent) != null) return;
        } catch (IllegalStateException | SecurityException denied) {
            android.util.Log.w("阿飞检测", "Service rejected: " + denied.getClass().getSimpleName());
        }
        session.stop(token);
        Toast.makeText(context, R.string.service_failed, Toast.LENGTH_LONG).show();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        session = ((MonitorApplication) getApplication()).currentSession();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (session == null || intent == null) {
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        long token = intent.getLongExtra(ROUND, 0);
        if (START.equals(intent.getAction()) && session.starting(token)) {
            startRound(token);
        } else if (STOP.equals(intent.getAction()) && owner != 0 && token == owner) {
            endRound(token);
        } else if (owner == 0 && session.mode() != Session.Mode.STARTING) {
            stopSelfResult(startId);
        }
        return START_NOT_STICKY;
    }

    private void startRound(long token) {
        owner = token;
        try {
            Notification notice = notification(token);
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, notice);
            }
            session.start(token, new Sampler(this, session.book), () -> main.post(() -> endRound(token)));
        } catch (RuntimeException error) {
            android.util.Log.e("阿飞检测", "Service startup: " + error.getClass().getSimpleName());
            endRound(token);
            Toast.makeText(this, R.string.service_failed, Toast.LENGTH_LONG).show();
            return;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        if (!manager.areNotificationsEnabled() || channel == null
                || channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            Toast.makeText(this, R.string.notification_off, Toast.LENGTH_LONG).show();
        }
    }

    private Notification notification(long token) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, getString(R.string.monitor_channel),
                NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        Intent stop = new Intent(this, MonitorService.class).setAction(STOP).putExtra(ROUND, token);
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent show = PendingIntent.getActivity(this, 0, open, flags);
        PendingIntent finish = PendingIntent.getService(this, (int) token, stop, flags);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.signal).setContentTitle(getString(R.string.monitor_title))
                .setContentText(getString(R.string.monitor_body)).setContentIntent(show)
                .setOngoing(true).setOnlyAlertOnce(true).setUsesChronometer(true)
                .setCategory(Notification.CATEGORY_SERVICE).setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(null, getString(R.string.stop), finish).build());
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }

    private void endRound(long token) {
        if (owner != token) return;
        session.stop(token);
        owner = 0;
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (session.mode() != Session.Mode.STARTING) stopSelf();
    }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (owner != 0) session.stop(owner);
        owner = 0;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
