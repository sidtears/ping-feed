package com.tapstamp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Keeps a live connection open to the database while "Instant sync" is on. The database pushes
 * a message the moment either phone logs a feed, and we then run a normal sync. Android needs a
 * small ongoing notification for any app that stays connected like this.
 */
public class SyncService extends Service {

    private static final String CHANNEL = "sync_service";

    private volatile boolean running = false;
    private volatile HttpURLConnection conn;
    private Thread worker;

    /** Starts or stops the service to match the sync settings. Safe to call at any time. */
    static void refresh(Context c) {
        Context a = c.getApplicationContext();
        Intent i = new Intent(a, SyncService.class);
        try {
            if (Sync.enabled(a) && Sync.instant(a)) a.startForegroundService(i);
            else a.stopService(i);
        } catch (Exception ignored) {
            // Android may refuse a start from the background; the next app open retries.
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Live sync", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Feed Log")
                .setContentText("Live sync with your partner is on")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(3, n);
        }

        if (!Sync.enabled(this) || !Sync.instant(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            running = true;
            worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    listen();
                }
            });
            worker.start();
        }
        return START_STICKY;
    }

    private void listen() {
        final Context c = getApplicationContext();
        long wait = 3000;
        while (running && Sync.enabled(c) && Sync.instant(c)) {
            try {
                String address = Sync.url(c) + "/families/" + Sync.code(c) + ".json"; // whole family: feeds and pings
                conn = (HttpURLConnection) new URL(address).openConnection();
                conn.setRequestProperty("Accept", "text/event-stream");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(75000); // the database sends a keep-alive about every 30 s
                if (conn.getResponseCode() != 200) throw new Exception("HTTP " + conn.getResponseCode());
                BufferedReader in = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                wait = 3000;
                String event = "";
                String line;
                while (running && (line = in.readLine()) != null) {
                    if (line.startsWith("event:")) {
                        event = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        // "put" and "patch" mean something changed (the first one is the full list).
                        if (event.equals("put") || event.equals("patch")) {
                            Ping.fromStream(c, line.substring(5).trim());
                            Vitamin.fromStream(c, line.substring(5).trim());
                            Sync.syncNow(c, null);
                        }
                    }
                }
            } catch (Exception e) {
                // Lost the connection: wait, then reconnect.
            } finally {
                if (conn != null) conn.disconnect();
            }
            if (!running) break;
            try {
                Thread.sleep(wait);
            } catch (InterruptedException ignored) {
                break;
            }
            wait = Math.min(wait * 2, 60000);
            Sync.syncNow(c, null); // catch up on anything missed while disconnected
        }
        running = false;
        stopSelf();
    }

    @Override
    public void onDestroy() {
        running = false;
        HttpURLConnection cn = conn;
        if (cn != null) {
            new Thread(cn::disconnect).start();
        }
        if (worker != null) worker.interrupt();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
