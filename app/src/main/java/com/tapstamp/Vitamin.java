package com.tapstamp;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.Calendar;

/**
 * Vitamin reminder at exactly 9:30 AM and 8:00 PM. It is "active" for one hour after each time
 * (or until you tap Given). While active, the widget blinks between the feed time and a
 * vitamin panel and a notification shows. Outside those hours nothing vitamin-related shows.
 * Whether it is active is always worked out from the clock, so a late alarm cannot break it.
 */
final class Vitamin {
    static final String ACTION_ALARM = "com.tapstamp.ACTION_VITAMIN";
    static final String ACTION_DONE = "com.tapstamp.ACTION_VITAMIN_DONE";
    static final int NOTIF_ID = 6;

    static final int SLOT_COUNT = 2;
    static final String DEFAULT_TEXT = "VITAMIN";
    private static final int[][] DEFAULT_SLOTS = {{9, 30}, {20, 0}}; // hour, minute
    private static final long EARLY_MS = 15 * 60000L; // a "given" up to 15 min before a time still counts
    private static final Object lock = new Object();
    private static final long WINDOW_MS = 60 * 60000L;       // how long the alert stays
    private static final long TEST_MS = 2 * 60000L;
    private static final String PREFS = "tapstamp_vitamin";
    private static final String CHANNEL = "vitamin_v1";

    private Vitamin() {}

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return p(c).getBoolean("on", true);
    }

    static void setEnabled(Context c, boolean on) {
        p(c).edit().putBoolean("on", on).apply();
        if (!on) cancelNotice(c);
        schedule(c);
        StampWidget.refreshAll(c);
    }

    // ---- settings: two times (hour -1 = off) and the blink text ----

    static int hour(Context c, int i) {
        return p(c).getInt("h" + i, DEFAULT_SLOTS[i][0]);
    }

    static int minute(Context c, int i) {
        return p(c).getInt("m" + i, DEFAULT_SLOTS[i][1]);
    }

    static void setSlot(Context c, int i, int hour, int minute) {
        p(c).edit().putInt("h" + i, hour).putInt("m" + i, minute).apply();
        schedule(c);
        StampWidget.refreshAll(c);
    }

    static String slotLabel(Context c, int i) {
        if (hour(c, i) < 0) return "Off";
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour(c, i));
        cal.set(Calendar.MINUTE, minute(c, i));
        return Store.time(cal.getTimeInMillis());
    }

    static String text(Context c) {
        String t = p(c).getString("text", DEFAULT_TEXT);
        return t.trim().isEmpty() ? DEFAULT_TEXT : t;
    }

    static void setText(Context c, String t) {
        t = t == null ? "" : t.replaceAll("[\\n\\r]", " ").trim();
        if (t.length() > 14) t = t.substring(0, 14);
        p(c).edit().putString("text", t.isEmpty() ? DEFAULT_TEXT : t).apply();
        StampWidget.refreshAll(c);
    }

    /** Start of this slot on the given day (0 = today, 1 = tomorrow), or 0 if the slot is off. */
    private static long slotTime(Context c, int dayOffset, int idx) {
        if (hour(c, idx) < 0) return 0;
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_MONTH, dayOffset);
        cal.set(Calendar.HOUR_OF_DAY, hour(c, idx));
        cal.set(Calendar.MINUTE, minute(c, idx));
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    private static long endOf(Context c, long start) {
        return start + (start == p(c).getLong("test", 0) ? TEST_MS : WINDOW_MS);
    }

    /** Start time of the vitamin slot that is on right now and not yet given, or -1. */
    static long active(Context c) {
        long now = System.currentTimeMillis();
        SharedPreferences sp = p(c);
        long given = sp.getLong("given", 0);
        long test = sp.getLong("test", 0);
        if (test > 0 && now >= test && now < test + TEST_MS && sp.getLong("testdone", 0) != test) return test;
        if (!enabled(c)) return -1;
        for (int i = 0; i < SLOT_COUNT; i++) {
            long s = slotTime(c, 0, i);
            if (s == 0) continue;
            // Given (on either phone) from a little before this time onwards switches it off.
            if (now >= s && now < s + WINDOW_MS && given < s - EARLY_MS) return s;
        }
        return -1;
    }

    /** The next moment something changes: a slot starting or an active alert ending. 0 = none. */
    private static long nextBoundary(Context c) {
        long now = System.currentTimeMillis();
        long best = 0;
        long test = p(c).getLong("test", 0);
        if (test > 0 && test + TEST_MS > now) best = test + TEST_MS;
        if (!enabled(c)) return best;
        for (int d = 0; d <= 1; d++) {
            for (int i = 0; i < SLOT_COUNT; i++) {
                long s = slotTime(c, d, i);
                if (s == 0) continue;
                long[] cands = {s, s + WINDOW_MS};
                for (long t : cands) {
                    if (t > now && (best == 0 || t < best)) best = t;
                }
            }
        }
        return best;
    }

    private static long nextSlotStart(Context c) {
        long now = System.currentTimeMillis();
        long best = 0;
        for (int d = 0; d <= 1; d++) {
            for (int i = 0; i < SLOT_COUNT; i++) {
                long s = slotTime(c, d, i);
                if (s != 0 && s > now && (best == 0 || s < best)) best = s;
            }
        }
        return best;
    }

    /** One line for the home screen. */
    static String statusLine(Context c) {
        if (!enabled(c)) return "Vitamin reminder: Off";
        if (active(c) != -1) return text(c) + " time now";
        if (nextSlotStart(c) == 0) return "Vitamin: no times set";
        String given = "";
        long g = p(c).getLong("given", 0);
        if (g >= Store.startOfDay(System.currentTimeMillis())) given = "  ·  last given " + Store.time(g);
        return "Vitamin: next " + Store.time(nextSlotStart(c)) + given;
    }

    private static PendingIntent alarmPending(Context c) {
        Intent i = new Intent(c, ReminderReceiver.class).setAction(ACTION_ALARM);
        return PendingIntent.getBroadcast(c, 103, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Sets one exact alarm for the next change. Safe to call as often as you like. */
    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = alarmPending(c);
        am.cancel(pi);
        long t = nextBoundary(c);
        if (t == 0) return;
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
        }
    }

    /** Runs when the alarm fires: update the widget, show the notice once, set the next alarm. */
    static void onAlarm(Context c) {
        StampWidget.refreshAll(c);
        long a = active(c);
        SharedPreferences sp = p(c);
        if (a != -1 && sp.getLong("notified", 0) != a) {
            sp.edit().putLong("notified", a).apply();
            post(c, a);
        }
        schedule(c);
    }

    /** "Given" button (widget panel, notification or app). */
    static void markDone(Context c) {
        long a = active(c);
        if (a == -1) return;
        long now = System.currentTimeMillis();
        boolean test = a == p(c).getLong("test", 0);
        if (test) {
            p(c).edit().putLong("testdone", a).apply();
        } else {
            p(c).edit().putLong("given", now).apply();
            sendGiven(c, now); // stops the blink on the other phone too
        }
        cancelNotice(c);
        Toast.makeText(c, "Vitamin given  " + Store.time(System.currentTimeMillis()),
                Toast.LENGTH_SHORT).show();
        StampWidget.refreshAll(c);
        schedule(c);
    }

    /** Shows the alert right now for two minutes, so you can see how it looks. */
    static void startTest(Context c) {
        p(c).edit().putLong("test", System.currentTimeMillis()).putLong("notified", 0).apply();
        onAlarm(c);
    }

    static void cancelNotice(Context c) {
        try {
            ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NOTIF_ID);
        } catch (Exception ignored) {
        }
    }

    private static void post(Context c, long slot) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Vitamin reminder",
                NotificationManager.IMPORTANCE_HIGH);
        ch.enableVibration(true);
        ch.setVibrationPattern(new long[]{0, 400, 200, 400});
        nm.createNotificationChannel(ch);

        boolean test = slot == p(c).getLong("test", 0);
        PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent done = PendingIntent.getBroadcast(c, 400,
                new Intent(c, StampWidget.class).setAction(ACTION_DONE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle((text(c).equals(DEFAULT_TEXT) ? "Vitamin time" : text(c)) + (test ? " (test)" : ""))
                .setContentText(test ? "This is how the alert looks" : "Scheduled for " + Store.time(slot) + ". Tap Given when done")
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(WINDOW_MS)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(c, R.drawable.ic_notif), "Given", done).build())
                .build();
        nm.notify(NOTIF_ID, n);
    }

    // ---- "Given" sync with the partner's phone (one small record, like Ping) ----

    private static void sendGiven(Context context, final long t) {
        final Context c = context.getApplicationContext();
        if (!Sync.enabled(c)) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject o = new JSONObject();
                    o.put("from", Ping.deviceId(c));
                    o.put("t", t);
                    Sync.http("PUT", Sync.url(c) + "/families/" + Sync.code(c) + "/vitamin.json", o.toString());
                } catch (Exception ignored) {
                }
            }
        }).start();
    }

    /** One line of data from the live connection. */
    static void fromStream(Context c, String data) {
        try {
            JSONObject e = new JSONObject(data);
            String path = e.optString("path", "");
            Object d = e.opt("data");
            if (!(d instanceof JSONObject)) return;
            if (path.equals("/vitamin")) {
                handleRemote(c, (JSONObject) d);
            } else if (path.equals("/")) {
                JSONObject v = ((JSONObject) d).optJSONObject("vitamin");
                if (v != null) handleRemote(c, v);
            }
        } catch (Exception ignored) {
        }
    }

    /** Called from the regular sync, so it also works when instant sync is off. */
    static void check(Context c) {
        try {
            String body = Sync.http("GET", Sync.url(c) + "/families/" + Sync.code(c) + "/vitamin.json", null).trim();
            if (body.isEmpty() || body.equals("null")) return;
            handleRemote(c, new JSONObject(body));
        } catch (Exception ignored) {
        }
    }

    private static void handleRemote(Context c, JSONObject o) {
        long t = o.optLong("t", 0);
        String from = o.optString("from", "");
        synchronized (lock) {
            if (from.isEmpty() || from.equals(Ping.deviceId(c)) || t <= p(c).getLong("given", 0)) return;
            if (t > System.currentTimeMillis() + 5 * 60000L) return; // clock nonsense
            p(c).edit().putLong("given", t).apply();
        }
        cancelNotice(c);
        StampWidget.refreshAll(c);
        schedule(c);
    }
}
