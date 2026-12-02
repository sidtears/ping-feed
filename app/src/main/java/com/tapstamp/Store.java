package com.tapstamp;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Saves feeds in SharedPreferences as records "id,time,ml,updated,deleted" joined by ";".
 * Every feed has an id and an "updated" stamp so two phones can merge their logs (see Sync).
 * Deleted feeds stay as hidden "tombstones" so a delete reaches the other phone too.
 * Older saves that hold only times ("time" or "time:ml") are converted on first load.
 */
final class Store {

    /** One feed: when it happened and how much (0 = not recorded). */
    static final class Feed {
        final String id;
        final long time;
        final int ml;
        final String who; // who gave the feed; null = keep the existing name when editing

        Feed(long time, int ml) {
            this(null, time, ml, null);
        }

        Feed(String id, long time, int ml, String who) {
            this.id = id;
            this.time = time;
            this.ml = ml;
            this.who = who;
        }
    }

    /** A stored feed record, including deleted ones. */
    static final class Rec {
        String id;
        long t;
        int ml;
        long upd;
        boolean del;
        String who = "";
    }

    private static final String PREFS = "tapstamp";
    private static final String KEY_OLD = "taps";
    private static final String KEY = "recs";
    private static final String KEY_LAST_ML = "last_ml";

    private Store() {}

    // ---- reading and writing ----

    private static String newId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /** All records, deleted ones included, in no particular order. */
    static synchronized List<Rec> allRecs(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        List<Rec> out = new ArrayList<>();
        if (!sp.contains(KEY)) {
            // Convert an older save, if there is one.
            String old = sp.getString(KEY_OLD, "");
            if (old.isEmpty()) return out;
            for (String s : old.split(",")) {
                try {
                    String[] p = s.split(":");
                    Rec r = new Rec();
                    r.t = Long.parseLong(p[0]);
                    r.ml = p.length > 1 ? Integer.parseInt(p[1]) : 0;
                    r.id = "m" + r.t;
                    r.upd = r.t;
                    out.add(r);
                } catch (NumberFormatException ignored) {
                }
            }
            write(c, out, false);
            sp.edit().remove(KEY_OLD).apply();
            return out;
        }
        String cur = sp.getString(KEY, "");
        if (cur.isEmpty()) return out;
        for (String s : cur.split(";")) {
            try {
                String[] p = s.split(",");
                Rec r = new Rec();
                r.id = p[0];
                r.t = Long.parseLong(p[1]);
                r.ml = Integer.parseInt(p[2]);
                r.upd = Long.parseLong(p[3]);
                r.del = "1".equals(p[4]);
                r.who = p.length > 5 ? p[5] : "";
                out.add(r);
            } catch (RuntimeException ignored) {
            }
        }
        return out;
    }

    /** Live (not deleted) records, oldest first. */
    private static List<Rec> live(List<Rec> all) {
        List<Rec> out = new ArrayList<>();
        for (Rec r : all) if (!r.del) out.add(r);
        Collections.sort(out, new Comparator<Rec>() {
            @Override
            public int compare(Rec a, Rec b) {
                return Long.compare(a.t, b.t);
            }
        });
        return out;
    }

    static synchronized List<Feed> feeds(Context c) {
        List<Feed> out = new ArrayList<>();
        for (Rec r : live(allRecs(c))) out.add(new Feed(r.id, r.t, r.ml, r.who));
        return out;
    }

    /** Just the times, oldest first. */
    static synchronized List<Long> all(Context c) {
        List<Long> out = new ArrayList<>();
        for (Feed f : feeds(c)) out.add(f.time);
        return out;
    }

    static synchronized void add(Context c, long time, int ml) {
        List<Rec> l = allRecs(c);
        Rec r = new Rec();
        r.id = newId();
        r.t = time;
        r.ml = ml;
        r.who = me(c);
        r.upd = System.currentTimeMillis();
        l.add(r);
        write(c, l, true);
    }

    /** Used by the widget and the notification button: repeats the last amount you chose. */
    static synchronized void add(Context c, long time) {
        add(c, time, lastMl(c));
    }

    static synchronized void remove(Context c, int index) {
        List<Rec> l = allRecs(c);
        List<Rec> lv = live(l);
        if (index < 0 || index >= lv.size()) return;
        Rec r = lv.get(index);
        r.del = true;
        r.upd = System.currentTimeMillis();
        write(c, l, true);
    }

    static synchronized void replace(Context c, int index, Feed f) {
        List<Rec> l = allRecs(c);
        List<Rec> lv = live(l);
        if (index < 0 || index >= lv.size()) return;
        Rec r = lv.get(index);
        r.t = f.time;
        r.ml = f.ml;
        if (f.who != null) r.who = clean(f.who);
        r.upd = System.currentTimeMillis();
        write(c, l, true);
    }

    static synchronized void clear(Context c) {
        List<Rec> l = allRecs(c);
        long now = System.currentTimeMillis();
        for (Rec r : l) {
            if (!r.del) {
                r.del = true;
                r.upd = now;
            }
        }
        write(c, l, true);
    }

    /** Adds feeds that are not already saved (same minute counts as the same feed). */
    static synchronized int merge(Context c, List<Feed> incoming) {
        List<Rec> l = allRecs(c);
        Set<Long> seen = new HashSet<>();
        for (Rec r : live(l)) seen.add(r.t / 60000L);
        int added = 0;
        long now = System.currentTimeMillis();
        for (Feed f : incoming) {
            if (seen.add(f.time / 60000L)) {
                Rec r = new Rec();
                r.id = newId();
                r.t = f.time;
                r.ml = f.ml;
                r.who = f.who == null ? "" : clean(f.who);
                r.upd = now;
                l.add(r);
                added++;
            }
        }
        if (added > 0) write(c, l, true);
        return added;
    }

    /** Merges records from the other phone: the newer "updated" stamp wins. True if anything changed. */
    static synchronized boolean applyRemote(Context c, List<Rec> remote) {
        List<Rec> local = allRecs(c);
        Map<String, Rec> byId = new HashMap<>();
        for (Rec r : local) byId.put(r.id, r);
        boolean changed = false;
        for (Rec r : remote) {
            Rec l = byId.get(r.id);
            if (l == null) {
                local.add(r);
                byId.put(r.id, r);
                changed = true;
            } else if (r.upd > l.upd) {
                l.t = r.t;
                l.ml = r.ml;
                l.who = r.who;
                l.upd = r.upd;
                l.del = r.del;
                changed = true;
            }
        }
        if (changed) write(c, local, false);
        return changed;
    }

    /** Your name on this phone, shown on feeds you log ("" = none). */
    static String me(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("me", "");
    }

    static void setMe(Context c, String name) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("me", clean(name)).apply();
    }

    /** Names are stored inside comma and semicolon separated text, so those characters go. */
    static String clean(String s) {
        if (s == null) return "";
        s = s.replaceAll("[,;|\\n\\r]", " ").trim();
        return s.length() > 20 ? s.substring(0, 20) : s;
    }

    static int lastMl(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_LAST_ML, 0);
    }

    static void setLastMl(Context c, int ml) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_LAST_ML, ml).apply();
    }

    private static void write(Context c, List<Rec> l, boolean pushToPartner) {
        SharedPreferences.Editor e = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        if (l.isEmpty()) {
            e.remove(KEY);
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < l.size(); i++) {
                if (i > 0) sb.append(';');
                Rec r = l.get(i);
                sb.append(r.id).append(',').append(r.t).append(',').append(r.ml).append(',')
                        .append(r.upd).append(',').append(r.del ? '1' : '0')
                        .append(',').append(clean(r.who));
            }
            e.putString(KEY, sb.toString());
        }
        e.commit();
        if (pushToPartner) Sync.syncNow(c, null);
    }

    // ---- formatting ----

    /** 12-hour time, hours and minutes only, e.g. "2:35 PM". */
    static String time(long millis) {
        return new SimpleDateFormat("h:mm a", Locale.getDefault()).format(new Date(millis));
    }

    /** e.g. "Thu 26 Nov". */
    static String date(long millis) {
        return new SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(new Date(millis));
    }

    static long startOfDay(long millis) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(millis);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    /** "Today", "Yesterday" or e.g. "Thu 26 Nov". */
    static String dayLabel(long millis) {
        long today = startOfDay(System.currentTimeMillis());
        long day = startOfDay(millis);
        if (day == today) return "Today";
        Calendar y = Calendar.getInstance();
        y.setTimeInMillis(today);
        y.add(Calendar.DAY_OF_MONTH, -1);
        if (day == y.getTimeInMillis()) return "Yesterday";
        return date(millis);
    }

    /** "45 min", "2h 50m". */
    static String dur(long ms) {
        long mins = Math.round(ms / 60000.0);
        if (mins < 60) return mins + " min";
        long h = mins / 60, m = mins % 60;
        return m == 0 ? h + "h" : h + "h " + m + "m";
    }

    /** One line for the share/backup text, e.g. "2026-11-27 15:55,90". */
    static String csvLine(Feed f) {
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(f.time));
        return when + "," + (f.ml > 0 ? String.valueOf(f.ml) : "");
    }
}
