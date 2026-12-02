package com.tapstamp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.RingtoneManager;

import java.util.List;

/** Shows the "time for a feed" notification, refreshes the widget, re-arms after a reboot. */
public class ReminderReceiver extends BroadcastReceiver {

    // Channel ids are new on purpose, so the sound settings below apply on every phone.
    static final String CHANNEL = "feed_reminders_v5";
    private static final String CHANNEL_QUIET = "feed_reminders_quiet_v3";

    @Override
    public void onReceive(Context context, Intent intent) {
        String act = intent.getAction();
        if (Vitamin.ACTION_ALARM.equals(act)) {
            Vitamin.onAlarm(context);
            return;
        }
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(act) || Intent.ACTION_TIME_CHANGED.equals(act)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(act)) {
            // An app update or a clock change cancels alarms: set them again.
            Reminder.reschedule(context);
            Reminder.scheduleSync(context);
            Vitamin.schedule(context);
            StampWidget.refreshAll(context);
            return;
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            Vitamin.schedule(context);
            Reminder.reschedule(context);
            Reminder.scheduleSync(context);
            SyncService.refresh(context);
            return;
        }
        if (Reminder.ACTION_SYNC.equals(intent.getAction())) {
            final PendingResult pending = goAsync();
            Reminder.scheduleSync(context);
            Sync.syncNow(context, new Runnable() {
                @Override
                public void run() {
                    pending.finish();
                }
            });
            return;
        }
        if (Reminder.ACTION_TICK.equals(intent.getAction())) {
            // Just refresh the "Next feed in ..." text and queue the next refresh.
            StampWidget.refreshAll(context);
            Reminder.scheduleTick(context);
            return;
        }
        // The feed is due: flip the widget to "Feed due now".
        StampWidget.refreshAll(context);
        if (!Reminder.enabled(context)) return;
        post(context);
    }

    /** Creates the sound and quiet channels (safe to call again). */
    static void ensureChannels(Context context) {
        NotificationManager nm =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.deleteNotificationChannel("feed_reminders");
        nm.deleteNotificationChannel("feed_reminders_v2");
        nm.deleteNotificationChannel("feed_reminders_v3");
        nm.deleteNotificationChannel("feed_reminders_quiet");
        nm.deleteNotificationChannel("feed_reminders_v4");
        nm.deleteNotificationChannel("feed_reminders_quiet_v2");

        // Normal: the phone's standard notification sound. Quiet hours: vibration only.
        NotificationChannel normal = new NotificationChannel(
                CHANNEL, "Feed reminders", NotificationManager.IMPORTANCE_HIGH);
        normal.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        normal.setBypassDnd(true);
        normal.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
        normal.enableVibration(false); // the 3 pulses are played by post() itself
        nm.createNotificationChannel(normal);

        NotificationChannel quiet = new NotificationChannel(
                CHANNEL_QUIET, "Feed reminders (quiet hours)", NotificationManager.IMPORTANCE_DEFAULT);
        quiet.setSound(null, null);
        quiet.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        quiet.enableVibration(false);
        nm.createNotificationChannel(quiet);

    }

    /** Three clear pulses, also on silent (like Ping), every time a feed is due. */
    private static void vibrateThree(Context context) {
        try {
            android.os.Vibrator v = (android.os.Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                long[] pattern = {0, 450, 300, 450, 300, 450};
                v.vibrate(android.os.VibrationEffect.createWaveform(pattern, -1),
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build());
            }
        } catch (Exception ignored) {
        }
    }

    /** Optional: lights the screen for a few seconds so the due notice is seen without touching the phone. */
    @SuppressWarnings("deprecation")
    private static void wakeScreen(Context context) {
        if (!Reminder.wake(context)) return;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
            android.os.PowerManager.WakeLock wl = pm.newWakeLock(
                    android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                            | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP
                            | android.os.PowerManager.ON_AFTER_RELEASE, "tapstamp:feeddue");
            wl.acquire(8000);
        } catch (Exception ignored) {
        }
    }

    private static android.media.Ringtone beep; // kept so it is not stopped early

    /** Shows the "time for a feed" notification (also used by the Test button). */
    static void post(Context context) {
        ensureChannels(context);
        NotificationManager nm =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);

        List<Long> taps = Store.all(context);
        String text = taps.isEmpty()
                ? "Tap to open Feed Log"
                : "Last feed was at " + Store.time(taps.get(taps.size() - 1));

        PendingIntent open = PendingIntent.getActivity(context, 0,
                new Intent(context, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // "Fed 90" / "Fed 120" log a feed right from the notification.
        Notification.Builder nb = new Notification.Builder(context,
                Reminder.isQuietNow(context) ? CHANNEL_QUIET : CHANNEL);
        for (int i = 0; i < Reminder.QUICK_ML.length; i++) {
            Intent fed = new Intent(context, StampWidget.class).setAction(StampWidget.ACTION_STAMP)
                    .putExtra(StampWidget.EXTRA_ML, Reminder.QUICK_ML[i]);
            PendingIntent fedPi = PendingIntent.getBroadcast(context, 200 + i, fed,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            nb.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(context, R.drawable.ic_notif),
                    "Fed " + Reminder.QUICK_ML[i] + " ml", fedPi).build());
        }
        nb.setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Time for a feed")
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (Reminder.lockNotice(context) && !taps.isEmpty()) {
            // Red "Feed due now" notice with a live timer since the last feed. It stays on the
            // lock screen until a feed is logged (here or on the other phone).
            long last = taps.get(taps.size() - 1);
            long mins = Math.max(0, (System.currentTimeMillis() - last) / 60000);
            int ml = Store.lastMl(context);
            nb.setContentTitle("Feed due now")
                    .setContentText("Last feed " + (mins / 60) + "h " + (mins % 60) + "m ago"
                            + (ml > 0 ? "  ·  " + ml + " ml" : ""))
                    .setAutoCancel(false)
                    .setColor(0xFFC62828)
                    .setWhen(last)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setCategory(Notification.CATEGORY_REMINDER);
        }
        Notification n = nb.build();
        nm.notify(1, n);
        vibrateThree(context);
        wakeScreen(context);

        // Safety net: if the phone's own settings have muted this channel, play the standard
        // notification sound ourselves (only outside quiet hours, with the ringer on and no Do Not Disturb).
        if (!Reminder.isQuietNow(context)) {
            try {
                NotificationChannel ch = nm.getNotificationChannel(CHANNEL);
                boolean muted = ch != null
                        && (ch.getSound() == null || ch.getImportance() < NotificationManager.IMPORTANCE_DEFAULT);
                android.media.AudioManager am =
                        (android.media.AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
                if (muted && am.getRingerMode() == android.media.AudioManager.RINGER_MODE_NORMAL
                        && nm.getCurrentInterruptionFilter() == NotificationManager.INTERRUPTION_FILTER_ALL) {
                    beep = RingtoneManager.getRingtone(context,
                            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION));
                    beep.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build());
                    beep.play();
                }
            } catch (Exception ignored) {
            }
        }
    }
}
