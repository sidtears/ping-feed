package com.tapstamp;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Feed history grouped by day. Log a feed now or at an earlier time (with an optional amount),
 * tap a feed to change or delete it, and use Menu for undo, sharing, reminder and theme settings.
 */
public class MainActivity extends Activity {

    private interface OnAmount {
        void picked(int ml);
    }

    /** One line in the list: either a day header or a feed. */
    private static final class Row {
        final String text;
        final int index;      // position in Store.feeds(), or -1 for a header
        final boolean header;

        Row(String text, int index, boolean header) {
            this.text = text;
            this.index = index;
            this.header = header;
        }
    }

    private static final String SETTINGS = "tapstamp_settings";
    private static final String KEY_THEME = "theme"; // 0 match phone, 1 light, 2 dark

    private boolean dark;
    private int bg, ink, sub, btn, peach, peachInk, divider, headerBg;

    private ArrayAdapter<Row> adapter;
    private final List<Row> rows = new ArrayList<>();
    private TextView count;
    private TextView lastTime, lastInfo, nextInfo, vitInfo;
    private Button vitBtn;
    private int coral;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dark = isDark();
        if (dark) {
            bg = 0xFF141B2D; ink = 0xFFE8EEF9; sub = 0xFF9AA8C4; btn = 0xFF2A3753;
            peach = 0xFFE8A08A; peachInk = 0xFF2A1A14; divider = 0xFF2A3550; headerBg = 0xFF1C2640;
            coral = 0xFFE8A08A;
        } else {
            bg = 0xFFFFF8F1; ink = 0xFF2F3E5C; sub = 0xFF6B7A99; btn = 0xFFCFE8F7;
            peach = 0xFFF7B7A3; peachInk = 0xFF2F3E5C; divider = 0xFFF0E4D8; headerBg = 0xFFFBEBDD;
            coral = 0xFFC2553F;
        }

        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (18 * d);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, (int) (36 * d), pad, pad);
        root.setBackgroundColor(bg);

        // Title row with the Menu button.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Feed Log");
        title.setTextSize(26);
        title.setTextColor(ink);
        title.setTypeface(null, Typeface.BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button menu = pill("Menu", btn, ink, d, 14);
        menu.setOnClickListener(v -> showMenu());
        top.addView(menu, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(top);

        // Home card: the last feed, how long ago, and the countdown to the next one.
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding((int) (18 * d), (int) (14 * d), (int) (18 * d), (int) (14 * d));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(headerBg);
        cardBg.setCornerRadius(28 * d);
        card.setBackground(cardBg);

        TextView lastLabel = new TextView(this);
        lastLabel.setText("Last feed");
        lastLabel.setTextSize(13);
        lastLabel.setTextColor(sub);
        card.addView(lastLabel);

        lastTime = new TextView(this);
        lastTime.setTextSize(38);
        lastTime.setTextColor(ink);
        lastTime.setTypeface(null, Typeface.BOLD);
        card.addView(lastTime);

        lastInfo = new TextView(this);
        lastInfo.setTextSize(15);
        lastInfo.setTextColor(ink);
        card.addView(lastInfo);

        nextInfo = new TextView(this);
        nextInfo.setTextSize(16);
        nextInfo.setTextColor(coral);
        nextInfo.setTypeface(null, Typeface.BOLD);
        nextInfo.setPadding(0, (int) (6 * d), 0, 0);
        card.addView(nextInfo);

        vitInfo = new TextView(this);
        vitInfo.setTextSize(14);
        vitInfo.setTextColor(sub);
        vitInfo.setPadding(0, (int) (4 * d), 0, 0);
        card.addView(vitInfo);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, (int) (12 * d), 0, (int) (10 * d));
        root.addView(card, cardLp);

        // Appears only while a vitamin alert is on (9:30 AM / 8 PM).
        vitBtn = pill("\uD83D\uDC8A  Vitamin given", 0xFFF4B942, 0xFF3A2600, d, 16);
        vitBtn.setTypeface(null, Typeface.BOLD);
        vitBtn.setVisibility(View.GONE);
        vitBtn.setOnClickListener(v -> {
            Vitamin.markDone(this);
            refreshVitamin();
        });
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (52 * d));
        vl.setMargins(0, 0, 0, (int) (10 * d));
        root.addView(vitBtn, vl);

        // One-tap logging: the two amounts you actually give.
        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        Button b90 = pill("90 ml", btn, ink, d, 20);
        b90.setTypeface(null, Typeface.BOLD);
        b90.setOnClickListener(v -> logQuick(90));
        Button b120 = pill("120 ml", peach, peachInk, d, 20);
        b120.setTypeface(null, Typeface.BOLD);
        b120.setOnClickListener(v -> logQuick(120));
        LinearLayout.LayoutParams ql = new LinearLayout.LayoutParams(0, (int) (62 * d), 1f);
        ql.setMargins(0, 0, (int) (4 * d), 0);
        quick.addView(b90, ql);
        LinearLayout.LayoutParams qr = new LinearLayout.LayoutParams(0, (int) (62 * d), 1f);
        qr.setMargins((int) (4 * d), 0, 0, 0);
        quick.addView(b120, qr);
        root.addView(quick);

        LinearLayout more = new LinearLayout(this);
        more.setOrientation(LinearLayout.HORIZONTAL);
        Button other = pill("Other amount", btn, ink, d, 13);
        other.setOnClickListener(v -> {
            final long now = System.currentTimeMillis(); // time of the tap, not of the choice
            pickAmount(ml -> addFeed(now, ml));
        });
        Button logEarlier = pill("Earlier feed", btn, ink, d, 13);
        logEarlier.setOnClickListener(v -> logEarlier());
        LinearLayout.LayoutParams ml1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ml1.setMargins(0, (int) (6 * d), (int) (4 * d), 0);
        LinearLayout.LayoutParams ml2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ml2.setMargins((int) (4 * d), (int) (6 * d), 0, 0);
        more.addView(other, ml1);
        more.addView(logEarlier, ml2);
        root.addView(more);

        // Makes the partner's phone vibrate (handy when the baby is with one of you).
        Button pingBtn = pill("Ping partner  ·  vibrate their phone", btn, ink, d, 13);
        pingBtn.setOnClickListener(v -> pingPartner());
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pl.setMargins(0, (int) (6 * d), 0, 0);
        root.addView(pingBtn, pl);

        count = new TextView(this);
        count.setTextSize(14);
        count.setTextColor(ink);
        count.setTypeface(null, Typeface.BOLD);
        count.setPadding(0, (int) (10 * d), 0, (int) (6 * d));
        root.addView(count);

        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(divider));
        list.setDividerHeight((int) d);
        adapter = new ArrayAdapter<Row>(this, android.R.layout.simple_list_item_1, rows) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                Row r = getItem(position);
                tv.setText(r.text);
                if (r.header) {
                    tv.setTextSize(13);
                    tv.setTypeface(null, Typeface.BOLD);
                    tv.setTextColor(sub);
                    tv.setBackgroundColor(headerBg);
                } else {
                    tv.setTextSize(16);
                    tv.setTypeface(null, Typeface.NORMAL);
                    tv.setTextColor(ink);
                    tv.setBackgroundColor(0x00000000);
                }
                return tv;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Row r = rows.get(position);
            if (!r.header) editFeed(r.index);
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        // Android 13+ needs permission before notifications can show.
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            Sync.syncNow(MainActivity.this, null);
            refreshCard();
            handler.postDelayed(this, 10000);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        Reminder.clearNotices(this);
        StampWidget.refreshAll(this);
        Reminder.reschedule(this);
        Reminder.scheduleSync(this);
        Vitamin.schedule(this);
        SyncService.refresh(this);
        reload();
        // While this screen is open, check the other phone every 10 seconds.
        Sync.listener = () -> runOnUiThread(this::reload);
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(poll);
        Sync.listener = null;
    }

    // ---------------------------------------------------------------- logging feeds

    private void logQuick(int ml) {
        addFeed(System.currentTimeMillis(), ml);
        Toast.makeText(this, "Logged " + ml + " ml", Toast.LENGTH_SHORT).show();
    }

    private void pingPartner() {
        if (!Sync.enabled(this)) {
            Toast.makeText(this, "Set up sync with your partner first (Menu → Sync with partner)",
                    Toast.LENGTH_LONG).show();
            return;
        }
        Ping.send(this, error -> runOnUiThread(() -> Toast.makeText(this,
                error == null ? "Ping sent" : "Couldn't send ping: " + error,
                error == null ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show()));
    }

    /** Fills the home card; also called every 10 seconds so "ago" and the countdown stay current. */
    private void refreshVitamin() {
        vitInfo.setText(Vitamin.statusLine(this));
        vitBtn.setVisibility(Vitamin.active(this) != -1 ? View.VISIBLE : View.GONE);
    }

    private void refreshCard() {
        refreshVitamin();
        List<Store.Feed> feeds = Store.feeds(this);
        if (feeds.isEmpty()) {
            lastTime.setText("--:--");
            lastInfo.setText("Tap 90 ml or 120 ml to log the first feed");
            nextInfo.setText("");
            return;
        }
        Store.Feed f = feeds.get(feeds.size() - 1);
        long now = System.currentTimeMillis();
        StringBuilder info = new StringBuilder();
        if (f.ml > 0) info.append(f.ml).append(" ml  ·  ");
        info.append(now - f.time < 60000 ? "just now" : Store.dur(now - f.time) + " ago");
        if (f.who != null && !f.who.isEmpty()) info.append("  ·  ").append(f.who);
        lastTime.setText(Store.time(f.time));
        lastInfo.setText(info.toString());
        long rem = f.time + Reminder.intervalMs(this) - now;
        nextInfo.setText(rem > 0 ? "Next feed in " + Reminder.left(rem) : "Feed due now");
    }

    private void addFeed(long time, int ml) {
        Store.add(this, time, ml);
        if (ml > 0) Store.setLastMl(this, ml);
        afterChange();
    }

    private void logEarlier() {
        Calendar now = Calendar.getInstance();
        new TimePickerDialog(this, dialogTheme(), (view, hour, minute) -> {
            Calendar c = Calendar.getInstance();
            c.set(Calendar.HOUR_OF_DAY, hour);
            c.set(Calendar.MINUTE, minute);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            long t = c.getTimeInMillis();
            if (t > System.currentTimeMillis()) t -= 24L * 60 * 60 * 1000; // that was yesterday
            final long when = t;
            pickAmount(ml -> addFeed(when, ml));
        }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), false).show();
    }

    private void pickAmount(final OnAmount cb) {
        final int[] amounts = {90, 120, 60, 150, 0};
        String[] labels = {"90 ml", "120 ml", "60 ml", "150 ml", "No amount"};
        builder().setTitle("How much?")
                .setItems(labels, (dlg, which) -> cb.picked(amounts[which]))
                .show();
    }

    private void editFeed(final int index) {
        final List<Store.Feed> feeds = Store.feeds(this);
        if (index < 0 || index >= feeds.size()) return;
        final Store.Feed f = feeds.get(index);
        String[] items = {"Change time", "Change amount", "Delete this feed"};
        builder().setTitle(Store.dayLabel(f.time) + "  ·  " + Store.time(f.time)
                        + (f.ml > 0 ? "  ·  " + f.ml + " ml" : ""))
                .setItems(items, (dlg, which) -> {
                    if (which == 0) {
                        final Calendar c = Calendar.getInstance();
                        c.setTimeInMillis(f.time);
                        new TimePickerDialog(this, dialogTheme(), (view, hour, minute) -> {
                            c.set(Calendar.HOUR_OF_DAY, hour);
                            c.set(Calendar.MINUTE, minute);
                            c.set(Calendar.SECOND, 0);
                            c.set(Calendar.MILLISECOND, 0);
                            Store.replace(this, index, new Store.Feed(c.getTimeInMillis(), f.ml));
                            afterChange();
                        }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), false).show();
                    } else if (which == 1) {
                        pickAmount(ml -> {
                            Store.replace(this, index, new Store.Feed(f.time, ml));
                            if (ml > 0) Store.setLastMl(this, ml);
                            afterChange();
                        });
                    } else {
                        Store.remove(this, index);
                        afterChange();
                    }
                })
                .show();
    }

    // ---------------------------------------------------------------- menu

    private void showMenu() {
        String[] items = {
                "Undo last feed",
                "Share log",
                "Restore from clipboard",
                "Sync with partner: " + syncLabel(),
                "Your name: " + (Store.me(this).isEmpty() ? "not set" : Store.me(this)),
                "Reminder notification: " + (Reminder.enabled(this) ? "On" : "Off"),
                "Reminder every: " + Reminder.intervalLabel(this),
                "Quiet hours: " + Reminder.quietLabel(this),
                "Theme: " + themeLabel(),
                "Test reminder sound",
                "Reminder sound settings",
                "Vitamin reminder: " + (Vitamin.enabled(this) ? "On" : "Off") + "  ·  settings",
                "Test vitamin alert",
                "Lock screen & night setup",
                "Delete all feeds"
        };
        builder().setItems(items, (dlg, which) -> {
            switch (which) {
                case 0:
                    int n = Store.feeds(this).size();
                    if (n > 0) {
                        Store.remove(this, n - 1);
                        afterChange();
                    }
                    break;
                case 1:
                    shareLog();
                    break;
                case 2:
                    restoreFromClipboard();
                    break;
                case 3:
                    syncMenu();
                    break;
                case 4:
                    askName();
                    break;
                case 5:
                    Reminder.setEnabled(this, !Reminder.enabled(this));
                    Toast.makeText(this, "Reminder notification: "
                            + (Reminder.enabled(this) ? "On" : "Off"), Toast.LENGTH_SHORT).show();
                    break;
                case 6:
                    pickInterval();
                    break;
                case 7:
                    pickQuiet();
                    break;
                case 8:
                    pickTheme();
                    break;
                case 9:
                    ReminderReceiver.post(this);
                    Toast.makeText(this, "Test reminder sent", Toast.LENGTH_SHORT).show();
                    break;
                case 10:
                    ReminderReceiver.ensureChannels(this);
                    Intent cs = new Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName())
                            .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, ReminderReceiver.CHANNEL);
                    startActivity(cs);
                    break;
                case 11:
                    vitaminMenu();
                    break;
                case 12:
                    Vitamin.startTest(this);
                    refreshVitamin();
                    Toast.makeText(this, "Test alert for 2 minutes. Go to your home screen to see the widget blink.",
                            Toast.LENGTH_LONG).show();
                    break;
                case 13:
                    lockScreenMenu();
                    break;
                default:
                    builder().setTitle("Delete all feeds?")
                            .setPositiveButton("Delete all", (d2, w) -> {
                                Store.clear(this);
                                afterChange();
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
            }
        }).show();
    }

    // ---------------------------------------------------------------- sync with partner

    private String syncLabel() {
        if (!Sync.enabled(this)) return "Off";
        String st = Sync.status(this);
        return st.isEmpty() ? "On" : "On (" + st + ")";
    }

    private void syncMenu() {
        if (Sync.enabled(this)) {
            String[] items = {"Share pairing code", "Sync now",
                    "Instant sync: " + (Sync.instant(this) ? "On" : "Off"), "Turn off sync"};
            builder().setTitle("Sync with partner")
                    .setItems(items, (dlg, which) -> {
                        if (which == 0) {
                            sharePairing();
                        } else if (which == 1) {
                            syncNowWithToast();
                        } else if (which == 2) {
                            Sync.setInstant(this, !Sync.instant(this));
                            Toast.makeText(this, Sync.instant(this)
                                    ? "Instant sync on" : "Instant sync off (checks every few minutes)",
                                    Toast.LENGTH_LONG).show();
                        } else {
                            builder().setTitle("Turn off sync?")
                                    .setMessage("Feeds stay on this phone, but stop matching your partner's phone.")
                                    .setPositiveButton("Turn off", (d2, w) -> {
                                        Sync.disable(this);
                                        Toast.makeText(this, "Sync is off", Toast.LENGTH_SHORT).show();
                                    })
                                    .setNegativeButton("Cancel", null)
                                    .show();
                        }
                    }).show();
        } else {
            String[] items = {"Set up sync (first phone)", "Join with a pairing code (second phone)"};
            builder().setTitle("Sync with partner")
                    .setItems(items, (dlg, which) -> {
                        if (which == 0) setupFirstPhone();
                        else joinWithCode();
                    }).show();
        }
    }

    private void lockScreenMenu() {
        String[] items = {
                "Lock-screen \"Feed due now\" notice: " + (Reminder.lockNotice(this) ? "On" : "Off"),
                "Wake the screen when a feed is due: " + (Reminder.wake(this) ? "On" : "Off"),
                "Do Not Disturb & lock-screen settings",
                "Lock-screen widget & always-on display"
        };
        builder().setTitle("Lock screen & night").setItems(items, (dlg, which) -> {
            if (which == 0) {
                Reminder.setLockNotice(this, !Reminder.lockNotice(this));
                Toast.makeText(this, Reminder.lockNotice(this)
                        ? "The red notice now stays until you log a feed"
                        : "The notice goes away when you open the app", Toast.LENGTH_LONG).show();
            } else if (which == 1) {
                Reminder.setWake(this, !Reminder.wake(this));
                Toast.makeText(this, "Wake screen: " + (Reminder.wake(this) ? "On" : "Off"),
                        Toast.LENGTH_SHORT).show();
            } else if (which == 2) {
                ReminderReceiver.ensureChannels(this);
                Intent cs = new Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName())
                        .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, ReminderReceiver.CHANNEL);
                startActivity(cs);
            } else {
                builder().setTitle("Lock-screen widget")
                        .setMessage("1. Keep \"Feed due now\" notice turned On. It shows on the lock screen "
                                + "with 90 ml / 120 ml buttons and a live timer since the last feed. On phones "
                                + "with an always-on display, set it to show notifications and the icon stays "
                                + "visible all night.\n\n"
                                + "2. Widget on the lock screen: Samsung: Settings > Lock screen and AOD > "
                                + "Widgets. Pixel: touch and hold the lock screen > Customize > Widgets. "
                                + "Feed Log is offered there if your phone supports it. If it is not listed, "
                                + "your phone does not allow third-party lock-screen widgets.\n\n"
                                + "3. Night: in the settings above, turn on \"Override Do Not Disturb\" so the "
                                + "alert is not hidden.")
                        .setPositiveButton("OK", null)
                        .show();
            }
        }).setNegativeButton("Close", null).show();
    }

    private void vitaminMenu() {
        String[] items = {
                "Reminder: " + (Vitamin.enabled(this) ? "On" : "Off"),
                "Time 1: " + Vitamin.slotLabel(this, 0),
                "Time 2: " + Vitamin.slotLabel(this, 1),
                "Blink text: " + Vitamin.text(this)
        };
        builder().setTitle("Vitamin reminder").setItems(items, (dlg, which) -> {
            if (which == 0) {
                Vitamin.setEnabled(this, !Vitamin.enabled(this));
                refreshVitamin();
                Toast.makeText(this, "Vitamin reminder: "
                        + (Vitamin.enabled(this) ? "On" : "Off"), Toast.LENGTH_SHORT).show();
            } else if (which == 1 || which == 2) {
                pickVitaminTime(which - 1);
            } else {
                askVitaminText();
            }
        }).setNegativeButton("Close", null).show();
    }

    private void pickVitaminTime(final int slot) {
        int h = Vitamin.hour(this, slot), m = Vitamin.minute(this, slot);
        if (h < 0) {
            h = slot == 0 ? 9 : 20;
            m = slot == 0 ? 30 : 0;
        }
        TimePickerDialog tp = new TimePickerDialog(this, dialogTheme(), (view, hour, minute) -> {
            Vitamin.setSlot(this, slot, hour, minute);
            refreshVitamin();
            Toast.makeText(this, "Vitamin time " + (slot + 1) + ": " + Vitamin.slotLabel(this, slot),
                    Toast.LENGTH_SHORT).show();
        }, h, m, false);
        tp.setButton(AlertDialog.BUTTON_NEUTRAL, "Turn off", (dd, w) -> {
            Vitamin.setSlot(this, slot, -1, 0);
            refreshVitamin();
            Toast.makeText(this, "Vitamin time " + (slot + 1) + " is off", Toast.LENGTH_SHORT).show();
        });
        tp.show();
    }

    private void askVitaminText() {
        final EditText et = input("For example Vitamin D drops", Vitamin.text(this));
        et.setSingleLine(true);
        builder().setTitle("Blink text")
                .setMessage("Shown on the widget while the alert blinks (up to 14 characters).")
                .setView(boxed(et))
                .setPositiveButton("Save", (d, w) -> Vitamin.setText(this, et.getText().toString()))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void askName() {
        final EditText et = input("For example Dad or Mum", Store.me(this));
        et.setSingleLine(true);
        builder().setTitle("Your name")
                .setMessage("Shown on the feeds you log, and on your partner's phone.")
                .setView(boxed(et))
                .setPositiveButton("Save", (d, w) -> {
                    Store.setMe(this, et.getText().toString());
                    reload();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private EditText input(String hint, String prefill) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(prefill);
        et.setSingleLine(false);
        et.setMaxLines(4);
        et.setTextColor(ink);
        et.setHintTextColor(sub);
        return et;
    }

    private FrameLayout boxed(EditText et) {
        FrameLayout f = new FrameLayout(this);
        int m = (int) (20 * getResources().getDisplayMetrics().density);
        f.setPadding(m, m / 2, m, 0);
        f.addView(et);
        return f;
    }

    private void setupFirstPhone() {
        final EditText et = input("https://your-project-default-rtdb.firebaseio.com", "");
        builder().setTitle("Your database address")
                .setMessage("Paste the Realtime Database address from Firebase (the setup steps explain where).")
                .setView(boxed(et))
                .setPositiveButton("Start sync", (d, w) -> {
                    String u = et.getText().toString().trim();
                    if (!u.startsWith("https://")) {
                        Toast.makeText(this, "The address must start with https://", Toast.LENGTH_LONG).show();
                        return;
                    }
                    Sync.enable(this, u, Sync.newCode());
                    syncNowWithToast();
                    sharePairing();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void joinWithCode() {
        String prefill = "";
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = cm.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
            String t = clip.getItemAt(0).getText().toString();
            if (Sync.parsePairing(t) != null) prefill = t.trim();
        }
        final EditText et = input("feedlog|https://...|code", prefill);
        builder().setTitle("Pairing code")
                .setMessage("Paste the pairing code your partner shared.")
                .setView(boxed(et))
                .setPositiveButton("Join", (d, w) -> {
                    String[] pr = Sync.parsePairing(et.getText().toString());
                    if (pr == null) {
                        Toast.makeText(this, "That is not a pairing code", Toast.LENGTH_LONG).show();
                        return;
                    }
                    Sync.enable(this, pr[0], pr[1]);
                    syncNowWithToast();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void sharePairing() {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, Sync.pairingText(this));
        startActivity(Intent.createChooser(send, "Send pairing code to your partner"));
    }

    private void syncNowWithToast() {
        Toast.makeText(this, "Syncing…", Toast.LENGTH_SHORT).show();
        Sync.syncNow(this, () -> runOnUiThread(() -> {
            String st = Sync.status(this);
            Toast.makeText(this, st.startsWith("Error") ? st : "Sync is working", Toast.LENGTH_LONG).show();
            reload();
        }));
    }

    private void pickInterval() {
        String[] labels = {"2 hours", "2 h 30 min", "3 hours", "4 hours"};
        builder().setTitle("Remind me every")
                .setItems(labels, (dlg, which) -> {
                    Reminder.setIntervalMin(this, Reminder.INTERVAL_CHOICES[which]);
                    afterChange();
                })
                .show();
    }

    private void pickQuiet() {
        String[] labels = {"Off", "10 PM – 6 AM", "9 PM – 7 AM", "11 PM – 5 AM"};
        builder().setTitle("Quiet hours (vibrate only)")
                .setItems(labels, (dlg, which) -> {
                    Reminder.setQuiet(this, Reminder.QUIET_CHOICES[which][0],
                            Reminder.QUIET_CHOICES[which][1]);
                    Toast.makeText(this, "Quiet hours: " + Reminder.quietLabel(this),
                            Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void pickTheme() {
        String[] labels = {"Match phone", "Light", "Dark"};
        builder().setTitle("Theme")
                .setItems(labels, (dlg, which) -> {
                    settings().edit().putInt(KEY_THEME, which).apply();
                    recreate();
                })
                .show();
    }

    // ---------------------------------------------------------------- share / restore

    private void shareLog() {
        List<Store.Feed> feeds = Store.feeds(this);
        if (feeds.isEmpty()) {
            Toast.makeText(this, "No feeds to share yet", Toast.LENGTH_SHORT).show();
            return;
        }
        StringBuilder sb = new StringBuilder("Feed Log (date time, ml)\n");
        for (Store.Feed f : feeds) sb.append(Store.csvLine(f)).append('\n');
        // Settings and pairing travel with the log, so a reinstall can bring everything back.
        sb.append("settings,").append(Store.me(this)).append(',').append(Reminder.intervalMin(this))
                .append(',').append(Reminder.quietStart(this)).append(',').append(Reminder.quietEnd(this))
                .append('\n');
        if (Sync.enabled(this)) sb.append("sync,").append(Sync.url(this)).append(',').append(Sync.code(this)).append('\n');
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, sb.toString());
        startActivity(Intent.createChooser(send, "Share feed log"));
    }

    /** Copy a shared log, then use this to put the feeds back, for example after reinstalling. */
    private void restoreFromClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0 || clip.getItemAt(0).getText() == null) {
            Toast.makeText(this, "Copy a shared feed log first", Toast.LENGTH_SHORT).show();
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        List<Store.Feed> found = new ArrayList<>();
        String syncUrl = null, syncCode = null;
        for (String line : clip.getItemAt(0).getText().toString().split("\n")) {
            String[] p = line.trim().split(",");
            if (p.length == 0) continue;
            if (p[0].equals("settings") && p.length >= 5) {
                try {
                    Store.setMe(this, p[1]);
                    Reminder.setIntervalMin(this, Integer.parseInt(p[2].trim()));
                    Reminder.setQuiet(this, Integer.parseInt(p[3].trim()), Integer.parseInt(p[4].trim()));
                } catch (NumberFormatException ignored) {
                }
                continue;
            }
            if (p[0].equals("sync") && p.length >= 3) {
                syncUrl = p[1].trim();
                syncCode = p[2].trim();
                continue;
            }
            try {
                long t = fmt.parse(p[0].trim()).getTime();
                int ml = 0;
                if (p.length > 1 && !p[1].trim().isEmpty()) ml = Integer.parseInt(p[1].trim());
                found.add(new Store.Feed(t, ml));
            } catch (ParseException | NumberFormatException ignored) {
                // Not a feed line, for example the title line.
            }
        }
        if (syncUrl != null && syncUrl.startsWith("https://") && !Sync.enabled(this)) {
            // Rejoin sync first so the other phone's copy comes back, then add anything still missing.
            Sync.enable(this, syncUrl, syncCode);
            final List<Store.Feed> rest = found;
            Sync.syncNow(this, () -> runOnUiThread(() -> {
                Store.merge(this, rest);
                afterChange();
                Toast.makeText(this, "Restored feeds, settings and sync", Toast.LENGTH_LONG).show();
            }));
            return;
        }
        int added = Store.merge(this, found);
        Toast.makeText(this, added == 0 ? "Nothing new to restore"
                : "Restored " + added + (added == 1 ? " feed" : " feeds"), Toast.LENGTH_SHORT).show();
        afterChange();
    }

    // ---------------------------------------------------------------- list

    private void afterChange() {
        Reminder.dropDueIfFed(this);
        StampWidget.refreshAll(this);
        Reminder.reschedule(this);
        reload();
    }

    private void reload() {
        List<Store.Feed> feeds = Store.feeds(this);
        rows.clear();

        // Group by day, newest day first and newest feed first inside each day.
        Map<Long, List<Integer>> days = new LinkedHashMap<>();
        for (int i = feeds.size() - 1; i >= 0; i--) {
            long day = Store.startOfDay(feeds.get(i).time);
            List<Integer> g = days.get(day);
            if (g == null) {
                g = new ArrayList<>();
                days.put(day, g);
            }
            g.add(i);
        }
        for (Map.Entry<Long, List<Integer>> e : days.entrySet()) {
            List<Integer> g = e.getValue();
            int total = 0;
            long newest = feeds.get(g.get(0)).time;
            long oldest = feeds.get(g.get(g.size() - 1)).time;
            for (int i : g) total += feeds.get(i).ml;

            StringBuilder h = new StringBuilder(Store.dayLabel(newest));
            h.append("  ·  ").append(g.size()).append(g.size() == 1 ? " feed" : " feeds");
            if (total > 0) h.append("  ·  ").append(total).append(" ml");
            if (g.size() >= 2) {
                h.append("  ·  avg gap ").append(Store.dur((newest - oldest) / (g.size() - 1)));
            }
            rows.add(new Row(h.toString(), -1, true));

            for (int i : g) {
                Store.Feed f = feeds.get(i);
                rows.add(new Row(Store.time(f.time) + (f.ml > 0 ? "  ·  " + f.ml + " ml" : "")
                        + (f.who != null && !f.who.isEmpty() ? "  ·  " + f.who : ""), i, false));
            }
        }
        adapter.notifyDataSetChanged();
        refreshCard();

        long startToday = Store.startOfDay(System.currentTimeMillis());
        int todayN = 0, todayMl = 0;
        for (Store.Feed f : feeds) {
            if (f.time >= startToday) {
                todayN++;
                todayMl += f.ml;
            }
        }
        count.setText(feeds.isEmpty() ? "No feeds logged yet"
                : "Today: " + todayN + (todayN == 1 ? " feed" : " feeds")
                + (todayMl > 0 ? "  ·  " + todayMl + " ml" : ""));
    }

    // ---------------------------------------------------------------- look and feel

    private SharedPreferences settings() {
        return getSharedPreferences(SETTINGS, Context.MODE_PRIVATE);
    }

    private boolean isDark() {
        int t = settings().getInt(KEY_THEME, 0);
        if (t == 2) return true;
        if (t == 1) return false;
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private String themeLabel() {
        int t = settings().getInt(KEY_THEME, 0);
        return t == 1 ? "Light" : t == 2 ? "Dark" : "Match phone";
    }

    private int dialogTheme() {
        return dark ? AlertDialog.THEME_DEVICE_DEFAULT_DARK : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT;
    }

    private AlertDialog.Builder builder() {
        return new AlertDialog.Builder(this, dialogTheme());
    }

    private Button pill(String text, int color, int textColor, float d, int sp) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(sp);
        b.setTextColor(textColor);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(24 * d);
        b.setBackground(shape);
        return b;
    }

    private LinearLayout.LayoutParams rowParams(float d) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, (int) (8 * d));
        return lp;
    }
}
