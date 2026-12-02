package com.tapstamp;

import android.app.NotificationManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;
import android.widget.Toast;

import java.util.List;

public class StampWidget extends AppWidgetProvider {

    static final String ACTION_STAMP = "com.tapstamp.ACTION_STAMP";
    /** Changes the amount of the newest feed (used by the 90 / 120 ml buttons). */
    static final String ACTION_SET_ML = "com.tapstamp.ACTION_SET_ML";
    static final String EXTRA_ML = "ml";

    private static final int SUB_NORMAL = 0xFF24324F;
    private static final int SUB_NEXT = 0xFFB3261E;

    @Override
    public void onReceive(Context context, Intent intent) {
        // Keep the process alive until the change has reached the other phone.
        final PendingResult pending = (ACTION_SET_ML.equals(intent.getAction())
                || ACTION_STAMP.equals(intent.getAction())) && Sync.enabled(context) ? goAsync() : null;
        handle(context, intent);
        if (pending != null) {
            Sync.syncNow(context, new Runnable() {
                @Override
                public void run() {
                    pending.finish();
                }
            });
        }
    }

    private void handle(Context context, Intent intent) {
        if (Ping.ACTION_REPLY.equals(intent.getAction())) {
            String msg = intent.getStringExtra(Ping.EXTRA_MSG);
            Ping.reply(context, msg);
            Toast.makeText(context, "Replied: " + msg, Toast.LENGTH_SHORT).show();
            return;
        }
        if (Vitamin.ACTION_DONE.equals(intent.getAction())) {
            Vitamin.markDone(context);
            return;
        }
        if (ACTION_SET_ML.equals(intent.getAction())) {
            int ml = intent.getIntExtra(EXTRA_ML, 0);
            List<Store.Feed> feeds = Store.feeds(context);
            if (ml > 0 && !feeds.isEmpty()) {
                int last = feeds.size() - 1;
                Store.replace(context, last, new Store.Feed(feeds.get(last).time, ml));
                Store.setLastMl(context, ml);
                NotificationManager nm = (NotificationManager)
                        context.getSystemService(Context.NOTIFICATION_SERVICE);
                nm.cancel(2);
                Toast.makeText(context, "Set to " + ml + " ml", Toast.LENGTH_SHORT).show();
                refreshAll(context);
            }
            return;
        }
        if (ACTION_STAMP.equals(intent.getAction())) {
            // Grab the time first, before anything else runs. Used by the widget tap and
            // by the "Fed 90 / Fed 120" buttons on the reminder notification.
            long now = System.currentTimeMillis();
            int chosen = intent.getIntExtra(EXTRA_ML, 0);
            if (chosen > 0) {
                Store.add(context, now, chosen);
                Store.setLastMl(context, chosen);
            } else {
                Store.add(context, now);
            }
            try {
                Reminder.reschedule(context);
                NotificationManager nm = (NotificationManager)
                        context.getSystemService(Context.NOTIFICATION_SERVICE);
                nm.cancel(1);
                if (chosen == 0) Reminder.showSavedNotice(context, now);
            } catch (Exception ignored) {
                // A reminder problem must never stop the feed from being saved.
            }
            int ml = Store.lastMl(context);
            Toast.makeText(context,
                    "Feed saved  " + Store.time(now) + (ml > 0 ? "  ·  " + ml + " ml" : ""),
                    Toast.LENGTH_SHORT).show();
            refreshAll(context);
            return;
        }
        super.onReceive(context, intent);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) {
            mgr.updateAppWidget(id, build(context));
        }
        try {
            Reminder.scheduleTick(context);
            Reminder.scheduleSync(context);
            SyncService.refresh(context);
            Vitamin.schedule(context);
        } catch (Exception ignored) {
        }
    }

    static void refreshAll(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(context, StampWidget.class));
        for (int id : ids) {
            mgr.updateAppWidget(id, build(context));
        }
    }

    private static RemoteViews build(Context context) {
        // While a vitamin alert is active the widget uses a layout that blinks between panels.
        long vit = Vitamin.active(context);
        RemoteViews rv = new RemoteViews(context.getPackageName(),
                vit != -1 ? R.layout.widget_vit : R.layout.widget);

        List<Long> taps = Store.all(context);
        if (taps.isEmpty()) {
            rv.setTextViewText(R.id.label, "TAP TO LOG");
            rv.setTextViewText(R.id.time, "--:--");
            rv.setTextViewText(R.id.sub, "No feeds yet");
            rv.setTextColor(R.id.sub, SUB_NORMAL);
        } else {
            long last = taps.get(taps.size() - 1);
            List<Store.Feed> feeds = Store.feeds(context);
            int lastMl = feeds.get(feeds.size() - 1).ml;
            rv.setTextViewText(R.id.label, lastMl > 0 ? "LAST · " + lastMl + " ml" : "LAST FEED");
            rv.setTextViewText(R.id.time, Store.time(last));

            long remaining = last + Reminder.intervalMs(context) - System.currentTimeMillis();
            rv.setTextViewText(R.id.sub, remaining > 0
                    ? "Next feed in " + Reminder.left(remaining)
                    : "Feed due now");
            rv.setTextColor(R.id.sub, SUB_NEXT);

            // Last 30 minutes before the next feed: the widget warms up from blue to amber,
            // orange and finally red at "Feed due now". Before that it keeps the calm look.
            int bgRes = R.drawable.widget_bg;
            int cLabel = 0xFF3E5478, cTime = 0xFF1F2B45, cSub = SUB_NEXT;
            if (remaining <= 30 * 60000L) {
                if (remaining > 20 * 60000L) {
                    bgRes = R.drawable.widget_bg_amber;
                } else if (remaining > 10 * 60000L) {
                    bgRes = R.drawable.widget_bg_orange;
                } else {
                    bgRes = R.drawable.widget_bg_red;
                }
                if (bgRes == R.drawable.widget_bg_red) {
                    cLabel = cTime = cSub = 0xFFFFFFFF;
                } else {
                    cLabel = 0xFF5A3A00;
                    cTime = 0xFF3A2400;
                    cSub = 0xFF7A2E00;
                }
            }
            rv.setInt(R.id.root, "setBackgroundResource", bgRes);
            rv.setTextColor(R.id.label, cLabel);
            rv.setTextColor(R.id.time, cTime);
            rv.setTextColor(R.id.sub, cSub);
        }

        Intent i = new Intent(context, StampWidget.class).setAction(ACTION_STAMP);
        PendingIntent pi = PendingIntent.getBroadcast(context, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (vit != -1) {
            rv.setTextViewText(R.id.vit_label, "\uD83D\uDC8A  " + Store.time(vit));
            rv.setTextViewText(R.id.vit_big, Vitamin.text(context));
            PendingIntent given = PendingIntent.getBroadcast(context, 1,
                    new Intent(context, StampWidget.class).setAction(Vitamin.ACTION_DONE),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            rv.setOnClickPendingIntent(R.id.feed_panel, pi);   // feed panel still logs a feed
            rv.setOnClickPendingIntent(R.id.vit_panel, given); // vitamin panel marks it given
        } else {
            rv.setOnClickPendingIntent(R.id.root, pi);
        }
        return rv;
    }
}
