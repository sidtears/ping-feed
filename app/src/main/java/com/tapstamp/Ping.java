package com.tapstamp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.graphics.drawable.Icon;
import android.os.VibrationEffect;
import android.os.Vibrator;

import org.json.JSONObject;

import java.security.SecureRandom;

/**
 * "Ping partner": makes the other phone vibrate. The ping is one small record at
 * /families/CODE/ping in the same database. The other phone gets it through the live
 * connection (instant), or through the regular sync check if instant sync is off.
 */
final class Ping {

    private static final String PREFS = "tapstamp_ping";
    private static final String CHANNEL = "ping";
    static final int NOTIF_ID = 5;
    static final int REPLY_NOTIF_ID = 7;
    static final String ACTION_REPLY = "com.tapstamp.ACTION_PING_REPLY";
    static final String EXTRA_MSG = "msg";
    private static final String CHANNEL_REPLY = "ping_reply";
    /** A ping older than this is ignored (for example one that was sent while we were offline). */
    private static final long MAX_AGE_MS = 2 * 60000L;

    private static final Object lock = new Object();

    private Ping() {}

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** A random id for this phone, so a phone never reacts to its own ping. */
    static String deviceId(Context c) {
        SharedPreferences sp = p(c);
        String id = sp.getString("device", "");
        if (id.isEmpty()) {
            id = Long.toHexString(new SecureRandom().nextLong());
            sp.edit().putString("device", id).apply();
        }
        return id;
    }

    interface Result {
        void done(String error); // null = sent
    }

    /** Sends a ping to the partner's phone. Runs in the background; result may be null. */
    static void send(Context context, final Result result) {
        final Context c = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String error = null;
                try {
                    if (!Sync.enabled(c)) throw new Exception("sync is not set up");
                    JSONObject o = new JSONObject();
                    o.put("from", deviceId(c));
                    o.put("w", Store.me(c));
                    long now = System.currentTimeMillis();
                    o.put("t", now);
                    Sync.http("PUT", Sync.url(c) + "/families/" + Sync.code(c) + "/ping.json", o.toString());
                    p(c).edit().putLong("sent", now).apply();
                } catch (Exception e) {
                    error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                }
                if (result != null) result.done(error);
            }
        }).start();
    }

    /** Called with one line of data from the live connection. */
    static void fromStream(Context c, String data) {
        try {
            JSONObject e = new JSONObject(data);
            String path = e.optString("path", "");
            Object d = e.opt("data");
            if (!(d instanceof JSONObject)) return;
            if (path.equals("/ping")) {
                handle(c, (JSONObject) d);
            } else if (path.equals("/pingreply")) {
                handleReply(c, (JSONObject) d);
            } else if (path.equals("/")) {
                JSONObject ping = ((JSONObject) d).optJSONObject("ping");
                if (ping != null) handle(c, ping);
                JSONObject rep = ((JSONObject) d).optJSONObject("pingreply");
                if (rep != null) handleReply(c, rep);
            }
        } catch (Exception ignored) {
        }
    }

    /** Called from the regular sync, so pings also arrive when instant sync is off. */
    static void check(Context c) {
        try {
            String body = Sync.http("GET", Sync.url(c) + "/families/" + Sync.code(c) + "/ping.json", null).trim();
            if (body.isEmpty() || body.equals("null")) return;
            handle(c, new JSONObject(body));
        } catch (Exception ignored) {
        }
    }

    /** Also polled by the regular sync (instant sync off). */
    static void checkReply(Context c) {
        try {
            String body = Sync.http("GET", Sync.url(c) + "/families/" + Sync.code(c) + "/pingreply.json", null).trim();
            if (body.isEmpty() || body.equals("null")) return;
            handleReply(c, new JSONObject(body));
        } catch (Exception ignored) {
        }
    }

    private static void handle(Context c, JSONObject o) {
        long t = o.optLong("t", 0);
        String from = o.optString("from", "");
        String who = Store.clean(o.optString("w", ""));
        synchronized (lock) {
            if (from.isEmpty() || from.equals(deviceId(c))) return;
            if (t <= p(c).getLong("last", 0)) return; // already handled
            p(c).edit().putLong("last", t).apply();
            if (System.currentTimeMillis() - t > MAX_AGE_MS) return; // too old
        }
        alert(c, who);
    }

    private static void alert(Context c, String who) {
        // Long vibration that also works when the phone is on silent.
        try {
            Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                long[] pattern = {0, 700, 250, 700, 250, 1000, 250, 700};
                v.vibrate(VibrationEffect.createWaveform(pattern, -1),
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build());
            }
        } catch (Exception ignored) {
        }
        // A heads-up notice (no sound, no extra vibration) so you can see who pinged.
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Partner ping",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
            PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            nm.notify(NOTIF_ID, new Notification.Builder(c, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notif)
                    .setContentTitle(who.isEmpty() ? "Your partner is pinging you" : who + " is pinging you")
                    .setContentText("Tap to open Feed Log")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setTimeoutAfter(10 * 60000L)
                    .addAction(replyAction(c, "Okay", 410))
                    .addAction(replyAction(c, "Feeding now", 411))
                    .build());
        } catch (Exception ignored) {
        }
    }

    // ---- Quick reply: "Okay" / "Feeding now" goes back to the phone that pinged ----

    /** Sends a short reply to the partner who pinged. */
    static void reply(Context context, final String msg) {
        final Context c = context.getApplicationContext();
        try {
            ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NOTIF_ID);
        } catch (Exception ignored) {
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (!Sync.enabled(c)) return;
                    JSONObject o = new JSONObject();
                    o.put("from", deviceId(c));
                    o.put("w", Store.me(c));
                    o.put("t", System.currentTimeMillis());
                    o.put("msg", msg == null ? "Okay" : msg);
                    Sync.http("PUT", Sync.url(c) + "/families/" + Sync.code(c) + "/pingreply.json", o.toString());
                } catch (Exception ignored) {
                }
            }
        }).start();
    }

    private static void handleReply(Context c, JSONObject o) {
        long t = o.optLong("t", 0);
        String from = o.optString("from", "");
        String who = Store.clean(o.optString("w", ""));
        String msg = Store.clean(o.optString("msg", ""));
        synchronized (lock) {
            if (from.isEmpty() || from.equals(deviceId(c)) || msg.isEmpty()) return;
            if (t <= p(c).getLong("lastreply", 0)) return; // already handled
            p(c).edit().putLong("lastreply", t).apply();
            long sent = p(c).getLong("sent", 0);
            long now = System.currentTimeMillis();
            if (sent == 0 || t < sent - 60000L || now - t > MAX_AGE_MS) return; // not an answer to our ping
        }
        showReply(c, who, msg);
    }

    private static void showReply(Context c, String who, String msg) {
        try {
            Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                v.vibrate(VibrationEffect.createWaveform(new long[]{0, 250, 150, 250}, -1),
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build());
            }
        } catch (Exception ignored) {
        }
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL_REPLY, "Ping replies",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
            PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            nm.notify(REPLY_NOTIF_ID, new Notification.Builder(c, CHANNEL_REPLY)
                    .setSmallIcon(R.drawable.ic_notif)
                    .setContentTitle((who.isEmpty() ? "Your partner" : who) + " replied")
                    .setContentText(msg)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setTimeoutAfter(10 * 60000L)
                    .build());
        } catch (Exception ignored) {
        }
    }

    private static Notification.Action replyAction(Context c, String label, int code) {
        PendingIntent pi = PendingIntent.getBroadcast(c, code,
                new Intent(c, StampWidget.class).setAction(ACTION_REPLY).putExtra(EXTRA_MSG, label),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_notif), label, pi).build();
    }
}
