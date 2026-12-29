package com.epona.market;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Tells the player when an item is on the auction house for their price. Looks only at the Epona Market website's listings, never signs in. */
public class Remind extends JobService {
    static final String SITE = "https://blackbox-fx.github.io/Epona-market/data/market.json", CHANNEL = "prices";
    static final int JOB = 1, EVERY = 15 * 60 * 1000; // more often is not possible for a closed app
    private static final Object ONE = new Object();

    // ---- the reminders: [{n: name, i: picture, t: [items], p: price each}]
    private static SharedPreferences store(Context c) { return c.getSharedPreferences("reminders", MODE_PRIVATE); }
    private static JSONArray read(Context c, String what) { try { return new JSONArray(store(c).getString(what, "[]")); } catch (JSONException e) { return new JSONArray(); } }
    static String all(Context c) { return read(c, "all").toString(); }

    /** @param price 0 to delete it */
    static void set(Context c, String name, int picture, String items, int price) {
        synchronized (ONE) {
            try {
                JSONArray old = read(c, "all"), now = new JSONArray(), told = read(c, "told"), rest = new JSONArray();
                for (int i = 0; i < old.length(); i++) if (!old.getJSONObject(i).getString("n").equals(name)) now.put(old.get(i));
                if (price > 0) now.put(new JSONObject().put("n", name).put("i", picture).put("t", new JSONArray(items)).put("p", price));
                for (int i = 0; i < told.length(); i++) if (!told.getJSONObject(i).getString("n").equals(name)) rest.put(told.get(i));
                store(c).edit().putString("all", now.toString()).putString("told", rest.toString()).remove("tag").apply();
            } catch (JSONException e) { return; }
        }
        c.getSystemService(NotificationManager.class).cancel(name, 1);
        plan(c);
    }
    static void plan(Context c) {
        JobScheduler s = c.getSystemService(JobScheduler.class);
        if (read(c, "all").length() == 0) { s.cancel(JOB); return; }
        channel(c);
        for (JobInfo j : s.getAllPendingJobs()) if (j.getId() == JOB) return;
        s.schedule(new JobInfo.Builder(JOB, new ComponentName(c, Remind.class)).setPeriodic(EVERY).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build());
    }
    private static void channel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) c.getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(CHANNEL, "Price reminders", NotificationManager.IMPORTANCE_HIGH));
    }

    // ---- looking
    /** @param rows [item, count, end, seller, bid, buyout, bidder] of each listing. Every listing is told once. */
    static void look(Context c, JSONArray rows) throws JSONException {
        synchronized (ONE) {
            JSONArray all = read(c, "all"), old = read(c, "told"), told = new JSONArray();
            long now = System.currentTimeMillis() / 1000;
            for (int i = 0; i < old.length(); i++) if (old.getJSONObject(i).getLong("e") > now - 7200) told.put(old.get(i));
            int before = told.length();
            for (int a = 0; a < all.length(); a++) {
                JSONObject r = all.getJSONObject(a);
                String name = r.getString("n");
                JSONArray items = r.getJSONArray("t"), best = null;
                int found = 0;
                for (int i = 0; i < rows.length(); i++) {
                    JSONArray l = rows.getJSONArray(i);
                    long count = Math.max(1, l.getLong(1)), buyout = l.getLong(5);
                    if (buyout <= 0 || buyout > r.getLong("p") * count || l.getLong(2) <= now || !has(items, l.getInt(0))) continue;
                    if (known(told, l, before)) continue;
                    told.put(new JSONObject().put("n", name).put("k", key(l)).put("e", l.getLong(2)));
                    found++;
                    if (best == null || (double) buyout / count < (double) best.getLong(5) / Math.max(1, best.getLong(1))) best = l;
                }
                if (best != null) tell(c, name, items, best, found - 1);
            }
            store(c).edit().putString("told", told.toString()).apply();
        }
    }
    private static boolean has(JSONArray a, int v) throws JSONException { for (int i = 0; i < a.length(); i++) if (a.getInt(i) == v) return true; return false; }
    private static String key(JSONArray l) throws JSONException { return l.getInt(0) + "|" + l.getInt(1) + "|" + l.getLong(5) + "|" + l.getString(3); }
    /** Is it one of the first so many that were told? The website's end times differ by some minutes from one update to the next. */
    private static boolean known(JSONArray told, JSONArray l, int before) throws JSONException {
        String key = key(l);
        for (int i = 0; i < before; i++) { JSONObject o = told.getJSONObject(i); if (o.getString("k").equals(key) && Math.abs(o.getLong("e") - l.getLong(2)) < 900) return true; }
        return false;
    }
    private static String gold(double v) { return String.format(Locale.US, "%,d", Math.round(v)); }
    private static void tell(Context c, String name, JSONArray items, JSONArray l, int more) throws JSONException {
        long count = Math.max(1, l.getLong(1)), buyout = l.getLong(5);
        String text = (count > 1 ? gold(count) + " for " + gold(buyout) + " gold (" + gold((double) buyout / count) + " each)" : gold(buyout) + " gold")
            + " from " + l.getString(3) + (more > 0 ? " · " + more + " more" : "");
        channel(c);
        Intent open = new Intent(c, Main.class).setAction("show " + name).putExtra("show", name).putExtra("items", items.toString());
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c).setDefaults(Notification.DEFAULT_ALL).setPriority(Notification.PRIORITY_HIGH);
        c.getSystemService(NotificationManager.class).notify(name, 1, b.setSmallIcon(R.drawable.bell).setColor(0xfff1c778).setContentTitle(name).setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build());
    }

    // ---- while the app is closed
    private volatile Thread working;
    @Override public boolean onStartJob(JobParameters job) {
        working = new Thread(() -> {
            try { fetch(); } catch (IOException | JSONException e) { /* the next time */ }
            jobFinished(job, false);
        });
        working.start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters job) { return false; }

    private void fetch() throws IOException, JSONException {
        HttpURLConnection h = (HttpURLConnection) new URL(SITE).openConnection();
        h.setConnectTimeout(15000); h.setReadTimeout(30000);
        String tag = store(this).getString("tag", "");
        if (!tag.isEmpty()) h.setRequestProperty("If-None-Match", tag);
        try {
            if (h.getResponseCode() != 200) return; // nothing new
            ByteArrayOutputStream b = new ByteArrayOutputStream(1 << 20);
            byte[] part = new byte[1 << 16];
            try (InputStream in = h.getInputStream()) { for (int n; (n = in.read(part)) > 0; ) b.write(part, 0, n); }
            look(this, new JSONObject(b.toString("UTF-8")).getJSONArray("rows"));
            String now = h.getHeaderField("ETag");
            store(this).edit().putString("tag", now == null ? "" : now).apply();
        } finally { h.disconnect(); }
    }
}
