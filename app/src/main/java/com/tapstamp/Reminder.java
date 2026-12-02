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

import java.util.Calendar;
import java.util.List;

/**
 * Settings and alarms for the next-feed reminder. Two kinds of alarm, both replaced by every
 * new feed:
 *  - the "due" alarm, one interval after the latest feed: flips the widget to "Feed due now"
 *    and shows the notification if reminders are on;
 *  - cheap "tick" alarms that only refresh the widget text ("Next feed in 10 mins").
 */
final class Reminder {
    static final String ACTION_TICK = "com.tapstamp.ACTION_TICK";
    static final String ACTION_SYNC = "com.tapstamp.ACTION_SYNC";
    static final int[] INTERVAL_CHOICES = {120, 150, 180, 240}; // minutes
    static final int[][] QUIET_CHOICES = {{-1, -1}, {22, 6}, {21, 7}, {23, 5}}; // start/end hour

    private static final String PREFS = "tapstamp_settings";
    private static final String KEY_ON = "reminder_on";
    private static final String KEY_INTERVAL = "interval_min";
    private static final String KEY_QS = "quiet_start";
    private static final String KEY_QE = "quiet_end";

    private Reminder() {}

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- settings ----

    static boolean enabled(Context c) {
        return p(c).getBoolean(KEY_ON, true);
    }

    static void setEnabled(Context c, boolean on) {
        p(c).edit().putBoolean(KEY_ON, on).apply();
        reschedule(c);
    }

    // ---- lock screen: a notice that stays until the feed is logged, optional screen wake ----

    static boolean lockNotice(Context c) {
        return p(c).getBoolean("lock_notice", true);
    }

    static void setLockNotice(Context c, boolean on) {
        p(c).edit().putBoolean("lock_notice", on).apply();
    }

    static boolean wake(Context c) {
        return p(c).getBoolean("wake", false);
    }

    static void setWake(Context c, boolean on) {
        p(c).edit().putBoolean("wake", on).apply();
    }

    /** True when the next feed time has passed and no feed has been logged since. */
    static boolean overdue(Context c) {
        List<Long> taps = Store.all(c);
        if (taps.isEmpty()) return false;
        return System.currentTimeMillis() >= taps.get(taps.size() - 1) + intervalMs(c);
    }

    /** Removes the "Feed due now" notice once a feed has been logged (here or on the other phone). */
    static void dropDueIfFed(Context c) {
        try {
            if (!(lockNotice(c) && overdue(c))) {
                ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(1);
            }
        } catch (Exception ignored) {
        }
    }

    static int intervalMin(Context c) {
        return p(c).getInt(KEY_INTERVAL, 180);
    }

    static long intervalMs(Context c) {
        return intervalMin(c) * 60000L;
    }

    static void setIntervalMin(Context c, int min) {
        p(c).edit().putInt(KEY_INTERVAL, min).apply();
        reschedule(c);
    }

    static String intervalLabel(Context c) {
        int m = intervalMin(c);
        return m % 60 == 0 ? (m / 60) + " h" : (m / 60) + " h " + (m % 60) + " min";
    }

    static void setQuiet(Context c, int start, int end) {
        p(c).edit().putInt(KEY_QS, start).putInt(KEY_QE, end).apply();
    }

    static int quietStart(Context c) {
        return p(c).getInt(KEY_QS, -1);
    }

    static int quietEnd(Context c) {
        return p(c).getInt(KEY_QE, -1);
    }

    static String quietLabel(Context c) {
        int s = p(c).getInt(KEY_QS, -1), e = p(c).getInt(KEY_QE, -1);
        return s < 0 ? "Off" : hourLabel(s) + " – " + hourLabel(e);
    }

    /** True during quiet hours, when the reminder should vibrate but not make a sound. */
    static boolean isQuietNow(Context c) {
        int s = p(c).getInt(KEY_QS, -1), e = p(c).getInt(KEY_QE, -1);
        if (s < 0 || s == e) return false;
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return s < e ? (h >= s && h < e) : (h >= s || h < e);
    }

    private static String hourLabel(int h) {
        return (h % 12 == 0 ? 12 : h % 12) + (h < 12 ? " AM" : " PM");
    }

    /** "10 mins", "1 min", "2h 40m". */
    static String left(long remainingMs) {
        long mins = (remainingMs + 59999) / 60000;
        if (mins < 1) mins = 1;
        if (mins >= 60) {
            long h = mins / 60, m = mins % 60;
            return m == 0 ? h + "h" : h + "h " + m + "m";
        }
        return mins == 1 ? "1 min" : mins + " mins";
    }

    // ---- "feed saved" notice with 90 / 120 ml buttons ----

    static final int[] QUICK_ML = {90, 120};

    /** A silent notice after a widget tap, so the amount can be set to 90 or 120 in one tap. */
    static void showSavedNotice(Context c, long time) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(
                "feed_saved", "Feed saved", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder b = new Notification.Builder(c, "feed_saved")
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Feed saved " + Store.time(time))
                .setContentText(Store.lastMl(c) > 0 ? Store.lastMl(c) + " ml. Wrong amount?" : "How much?")
                .setAutoCancel(true)
                .setTimeoutAfter(10 * 60 * 1000L);
        for (int i = 0; i < QUICK_ML.length; i++) {
            Intent in = new Intent(c, StampWidget.class).setAction(StampWidget.ACTION_SET_ML)
                    .putExtra(StampWidget.EXTRA_ML, QUICK_ML[i]);
            PendingIntent pi = PendingIntent.getBroadcast(c, 300 + i, in,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(c, R.drawable.ic_notif), QUICK_ML[i] + " ml", pi).build());
        }
        nm.notify(2, b.build());
    }

    /** Removes the reminder, "feed saved" and partner notices (not the live-sync one). */
    static void clearNotices(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            dropDueIfFed(c); // the "Feed due now" notice stays until you log a feed
            nm.cancel(2);
            nm.cancel(4);
            nm.cancel(Ping.NOTIF_ID);
            nm.cancel(Vitamin.NOTIF_ID);
            nm.cancel(Ping.REPLY_NOTIF_ID);
        } catch (Exception ignored) {
        }
    }

    // ---- alarms ----

    /** Cancels pending alarms and sets new ones from the latest feed, if there is one. */
    static void reschedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.cancel(duePending(c));
        am.cancel(tickPending(c));

        List<Long> taps = Store.all(c);
        if (taps.isEmpty()) return;

        long due = taps.get(taps.size() - 1) + intervalMs(c);
        if (due <= System.currentTimeMillis()) return;

        PendingIntent pi = duePending(c);
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, pi);
        }
        scheduleTick(c);
    }

    /**
     * Sets the next widget refresh for the moment the displayed time changes: every minute in
     * the last hour, every 5 minutes before that. Non-waking, so it costs almost no battery.
     */
    static void scheduleTick(Context c) {
        List<Long> taps = Store.all(c);
        if (taps.isEmpty()) return;
        long due = taps.get(taps.size() - 1) + intervalMs(c);
        long remaining = due - System.currentTimeMillis();
        if (remaining <= 60000) return; // the due alarm covers the last minute

        long step = remaining > 3600000L ? 300000L : 60000L;
        long k = (remaining - 1) / step;
        long next = due - k * step;

        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.set(AlarmManager.RTC, next, tickPending(c));
    }

    /** Background sync every few minutes while sync is on (the phone may delay it while asleep). */
    static void scheduleSync(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = syncPending(c);
        if (!Sync.enabled(c)) {
            am.cancel(pi);
            return;
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC, System.currentTimeMillis() + 5 * 60000L, pi);
    }

    private static PendingIntent syncPending(Context c) {
        Intent i = new Intent(c, ReminderReceiver.class).setAction(ACTION_SYNC);
        return PendingIntent.getBroadcast(c, 102, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent duePending(Context c) {
        Intent i = new Intent(c, ReminderReceiver.class);
        return PendingIntent.getBroadcast(c, 100, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent tickPending(Context c) {
        Intent i = new Intent(c, ReminderReceiver.class).setAction(ACTION_TICK);
        return PendingIntent.getBroadcast(c, 101, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
