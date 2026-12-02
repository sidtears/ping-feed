package com.tapstamp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps the feed log the same on two phones through a Firebase Realtime Database, using plain
 * web requests (no extra libraries). Every feed is stored under
 * /families/CODE/feeds/ID. The newer "updated" stamp wins when both phones changed the same feed.
 */
final class Sync {

    interface Listener {
        void changed();
    }

    /** Set by the history screen while it is open, so it can redraw when the other phone logs. */
    static volatile Listener listener;

    private static final String PREFS = "tapstamp_sync";
    private static final String CODE_CHARS = "abcdefghjkmnpqrstuvwxyz23456789";

    private static final AtomicBoolean busy = new AtomicBoolean(false);
    private static volatile boolean again = false;
    private static final List<Runnable> waiters = new ArrayList<>();

    private Sync() {}

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- setup ----

    static boolean enabled(Context c) {
        return !url(c).isEmpty() && !code(c).isEmpty();
    }

    static String url(Context c) {
        return p(c).getString("url", "");
    }

    static String code(Context c) {
        return p(c).getString("code", "");
    }

    static void enable(Context c, String url, String code) {
        String u = url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        p(c).edit().putString("url", u).putString("code", code.trim()).remove("err").apply();
        Reminder.scheduleSync(c);
        SyncService.refresh(c);
    }

    static void disable(Context c) {
        p(c).edit().clear().apply();
        Reminder.scheduleSync(c);
        SyncService.refresh(c);
    }

    /** Instant sync keeps a live connection open (needs a small ongoing notification). */
    static boolean instant(Context c) {
        return p(c).getBoolean("instant", true);
    }

    static void setInstant(Context c, boolean on) {
        p(c).edit().putBoolean("instant", on).apply();
        SyncService.refresh(c);
    }

    static String newCode() {
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) sb.append(CODE_CHARS.charAt(r.nextInt(CODE_CHARS.length())));
        return sb.toString();
    }

    /** One text the second phone pastes to join: web address plus family code. */
    static String pairingText(Context c) {
        return "feedlog|" + url(c) + "|" + code(c);
    }

    /** Returns {url, code}, or null if the text is not a pairing code. */
    static String[] parsePairing(String text) {
        if (text == null) return null;
        String[] parts = text.trim().split("\\|");
        if (parts.length != 3 || !parts[0].equals("feedlog")) return null;
        if (!parts[1].startsWith("https://") || parts[2].trim().length() < 8) return null;
        return new String[]{parts[1].trim(), parts[2].trim()};
    }

    /** "OK 2:35 PM", an error text, or "" if nothing has run yet. */
    static String status(Context c) {
        SharedPreferences sp = p(c);
        String err = sp.getString("err", "");
        if (!err.isEmpty()) return err;
        long ok = sp.getLong("ok", 0);
        return ok == 0 ? "" : "OK " + Store.time(ok);
    }

    // ---- syncing ----

    /** Pulls the other phone's changes and sends ours. Runs in the background; done may be null. */
    static void syncNow(final Context context, final Runnable done) {
        final Context c = context.getApplicationContext();
        if (!enabled(c)) {
            if (done != null) done.run();
            return;
        }
        if (!busy.compareAndSet(false, true)) {
            again = true; // a run is in progress; it will go round once more
            if (done != null) {
                synchronized (waiters) {
                    waiters.add(done);
                }
            }
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    do {
                        again = false;
                        try {
                            doSync(c);
                            p(c).edit().putLong("ok", System.currentTimeMillis()).remove("err").apply();
                        } catch (Exception e) {
                            String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                            p(c).edit().putString("err", "Error: " + m).apply();
                        }
                    } while (again);
                } finally {
                    busy.set(false);
                    if (done != null) done.run();
                    List<Runnable> w;
                    synchronized (waiters) {
                        w = new ArrayList<>(waiters);
                        waiters.clear();
                    }
                    for (Runnable r : w) r.run();
                }
            }
        }).start();
    }

    private static void doSync(Context c) throws Exception {
        String base = url(c) + "/families/" + code(c) + "/feeds";
        Ping.check(c); // also picks up a "ping partner" vibrate request
        Ping.checkReply(c); // and a reply to our ping
        Vitamin.check(c); // and "vitamin given" from the other phone

        // 1. Pull everything the other phone has.
        String body = http("GET", base + ".json", null).trim();
        Map<String, Store.Rec> remote = new HashMap<>();
        if (!body.equals("null") && !body.isEmpty()) {
            JSONObject all = new JSONObject(body);
            Iterator<String> it = all.keys();
            while (it.hasNext()) {
                String id = it.next();
                JSONObject o = all.optJSONObject(id);
                if (o == null) continue;
                Store.Rec r = new Store.Rec();
                r.id = id;
                r.t = o.getLong("t");
                r.ml = o.optInt("ml", 0);
                r.upd = o.getLong("u");
                r.del = o.optInt("d", 0) == 1;
                r.who = Store.clean(o.optString("w", ""));
                remote.put(id, r);
            }
        }

        // 2. Merge it into this phone.
        List<Long> before = Store.all(c);
        Set<String> known = new HashSet<>();
        for (Store.Rec r : Store.allRecs(c)) known.add(r.id);
        boolean changed = Store.applyRemote(c, new ArrayList<>(remote.values()));

        // 3. Send what the other side lacks or has older.
        for (Store.Rec l : Store.allRecs(c)) {
            Store.Rec r = remote.get(l.id);
            if (r == null || l.upd > r.upd) {
                JSONObject o = new JSONObject();
                o.put("t", l.t);
                o.put("ml", l.ml);
                o.put("u", l.upd);
                o.put("d", l.del ? 1 : 0);
                o.put("w", l.who);
                http("PUT", base + "/" + l.id + ".json", o.toString());
            }
        }

        // 4. Refresh this phone if the other one changed something.
        if (changed) {
            // Tell this phone when the partner just logged a feed (the newest new one only).
            Store.Rec fresh = null;
            for (Store.Rec r : remote.values()) {
                if (known.contains(r.id) || r.del || r.who.isEmpty()
                        || r.who.equals(Store.me(c))
                        || System.currentTimeMillis() - r.t > 15 * 60000L) continue;
                if (fresh == null || r.t > fresh.t) fresh = r;
            }
            if (fresh != null) notifyPartner(c, fresh);
            List<Store.Feed> feeds = Store.feeds(c);
            for (int i = feeds.size() - 1; i >= 0; i--) {
                if (feeds.get(i).ml > 0) {
                    Store.setLastMl(c, feeds.get(i).ml);
                    break;
                }
            }
            List<Long> after = Store.all(c);
            long lastBefore = before.isEmpty() ? 0 : before.get(before.size() - 1);
            long lastAfter = after.isEmpty() ? 0 : after.get(after.size() - 1);
            try {
                if (lastAfter != lastBefore) {
                    // A feed was logged on the other phone: drop our "time for a feed" notices.
                    NotificationManager nm = (NotificationManager)
                            c.getSystemService(Context.NOTIFICATION_SERVICE);
                    nm.cancel(1);
                    nm.cancel(2);
                }
                Reminder.reschedule(c);
            } catch (Exception ignored) {
            }
            StampWidget.refreshAll(c);
            Listener l = listener;
            if (l != null) l.changed();
        }
    }

    private static void notifyPartner(Context c, Store.Rec r) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(
                    "partner_feeds", "Partner feeds", NotificationManager.IMPORTANCE_LOW));
            PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            nm.notify(4, new Notification.Builder(c, "partner_feeds")
                    .setSmallIcon(R.drawable.ic_notif)
                    .setContentTitle(r.who + " logged a feed")
                    .setContentText(Store.time(r.t) + (r.ml > 0 ? "  ·  " + r.ml + " ml" : ""))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .setTimeoutAfter(3 * 60 * 60000L)
                    .build());
        } catch (Exception ignored) {
        }
    }

    static String http(String method, String address, String json) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        try {
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestMethod(method);
            if (json != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                OutputStream o = conn.getOutputStream();
                o.write(json.getBytes("UTF-8"));
                o.close();
            }
            int code = conn.getResponseCode();
            InputStream in = code < 400 ? conn.getInputStream() : conn.getErrorStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            if (in != null) {
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0) buf.write(b, 0, n);
                in.close();
            }
            if (code >= 400) {
                throw new IOException(code == 401 || code == 403
                        ? "database rules block access (HTTP " + code + ")"
                        : "server said HTTP " + code);
            }
            return buf.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }
}
