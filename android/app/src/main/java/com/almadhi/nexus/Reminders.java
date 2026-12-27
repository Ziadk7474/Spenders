package com.almadhi.nexus;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Cheque reminders with the app closed. Same rules and same words as the app (M8 · CHEQUES) and reminders/worker.mjs.
 * The app hands over the pending cheques and the reminder times; the phone sets an exact alarm for the next one.
 * Every few hours, and right before a reminder shows, the cheque list is read again from Firebase (read only),
 * so a cheque added or cleared on the PC counts too. Nothing is ever written to the database from here.
 */
final class Reminders {
    static final String CH = "cheques", ACT_FIRE = "com.almadhi.nexus.FIRE", ACT_TEST = "com.almadhi.nexus.TEST";
    private static final String TAG = "nexus";
    private static final long LATE = 24 * 3600000L;

    static final class Trig { long t; JSONObject q; String key; }

    static SharedPreferences sp(Context c) { return c.getSharedPreferences("rem", Context.MODE_PRIVATE); }

    /* ── from the app ── */
    static synchronized void save(Context c, JSONObject o) throws Exception {
        SharedPreferences p = sp(c);
        boolean first = !p.contains("data");
        JSONObject auth = o.optJSONObject("auth");
        o.remove("auth");
        SharedPreferences.Editor e = p.edit().putString("data", o.toString());
        if (auth != null && !auth.optString("rt").isEmpty()) e.putString("auth", auth.toString());
        e.commit();
        if (first) markPast(c);   /* a new phone does not ring for things from yesterday */
        schedule(c);
        job(c);
    }

    static synchronized void forget(Context c) {
        sp(c).edit().clear().commit();
        alarm(c).cancel(pi(c, ACT_FIRE));
        c.getSystemService(JobScheduler.class).cancel(1);
    }

    /* ── when ── */
    static List<Trig> triggers(JSONObject d, long now) {
        List<Trig> out = new ArrayList<>();
        JSONArray qs = d.optJSONArray("cheques"), rules = d.optJSONArray("rules");
        JSONObject custom = d.optJSONObject("custom");
        ZoneId z = ZoneId.systemDefault();
        LocalDate today = Instant.ofEpochMilli(now).atZone(z).toLocalDate();
        String firstTime = null;
        if (rules != null) for (int i = 0; i < rules.length(); i++) { JSONObject r = rules.optJSONObject(i); if (r == null) continue; String t = r.optString("time", ""); if (firstTime == null || t.compareTo(firstTime) < 0) firstTime = t; }
        for (int i = 0; qs != null && i < qs.length(); i++) {
            JSONObject q = qs.optJSONObject(i); if (q == null || q.optBoolean("cleared")) continue;
            LocalDate date; try { date = LocalDate.parse(q.optString("date").substring(0, 10)); } catch (Exception e) { continue; }
            long n = ChronoUnit.DAYS.between(today, date);
            if (n < -60) continue;
            String id = q.optString("id");
            for (int k = 0; rules != null && k < rules.length(); k++) {
                JSONObject r = rules.optJSONObject(k); if (r == null) continue;
                add(out, q, date.minusDays(Math.max(0, r.optInt("days"))), r.optString("time"), z, id + "|r|");
            }
            JSONArray own = custom == null ? null : custom.optJSONArray(id);
            for (int k = 0; own != null && k < own.length(); k++) {
                String[] p = own.optString(k).split("T");
                try { if (p.length > 1) add(out, q, LocalDate.parse(p[0]), p[1], z, id + "|c|"); } catch (Exception ignored) { }
            }
            if (d.optBoolean("overdue") && firstTime != null)
                for (int a = 0; a < 2; a++) { LocalDate day = today.plusDays(a); if (date.isBefore(day)) add(out, q, day, firstTime, z, id + "|o|"); }
        }
        return out;
    }
    private static void add(List<Trig> out, JSONObject q, LocalDate d, String time, ZoneId z, String key) {
        int h = 9, m = 0; try { String[] p = time.split(":"); h = Integer.parseInt(p[0]); m = Integer.parseInt(p[1].substring(0, 2)); } catch (Exception ignored) { }
        Trig t = new Trig(); t.q = q; t.t = LocalDateTime.of(d, LocalTime.of(Math.min(23, h), Math.min(59, m))).atZone(z).toInstant().toEpochMilli(); t.key = key + t.t; out.add(t);
    }

    private static JSONObject data(Context c) { try { return new JSONObject(sp(c).getString("data", "{}")); } catch (Exception e) { return new JSONObject(); } }
    private static JSONObject fired(Context c) { try { return new JSONObject(sp(c).getString("fired", "{}")); } catch (Exception e) { return new JSONObject(); } }

    private static void markPast(Context c) throws Exception {
        long now = System.currentTimeMillis(); JSONObject f = fired(c);
        for (Trig t : triggers(data(c), now)) if (t.t <= now) f.put(t.key, now);
        sp(c).edit().putString("fired", f.toString()).commit();
    }

    static synchronized void schedule(Context c) {
        JSONObject d = data(c); AlarmManager am = alarm(c); PendingIntent pi = pi(c, ACT_FIRE);
        long now = System.currentTimeMillis(), next = Long.MAX_VALUE;
        if (d.optBoolean("on")) for (Trig t : triggers(d, now)) if (t.t > now && t.t < next) next = t.t;
        am.cancel(pi);
        if (next == Long.MAX_VALUE) { Log.i(TAG, "no reminder ahead"); return; }
        exact(am, next, pi);
        sp(c).edit().putLong("next", next).apply();
        Log.i(TAG, "next reminder " + Instant.ofEpochMilli(next));
    }
    private static void exact(AlarmManager am, long t, PendingIntent pi) {
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
    }
    static void test(Context c) { exact(alarm(c), System.currentTimeMillis() + 15000, pi(c, ACT_TEST)); }
    private static AlarmManager alarm(Context c) { return c.getSystemService(AlarmManager.class); }
    private static PendingIntent pi(Context c, String a) { return PendingIntent.getBroadcast(c, 0, new Intent(a).setClass(c, ReminderReceiver.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE); }

    /* ── now ── */
    static synchronized void fire(Context c) {
        try {
            JSONObject d = data(c), f = fired(c); long now = System.currentTimeMillis();
            if (d.optBoolean("on")) {
                Map<String, JSONObject> due = new LinkedHashMap<>();
                for (Trig t : triggers(d, now)) if (t.t <= now + 1000 && now - t.t < LATE && !f.has(t.key)) { due.put(t.q.optString("id"), t.q); f.put(t.key, now); }
                for (Iterator<String> i = f.keys(); i.hasNext(); ) if (now - f.optLong(i.next()) > 90 * 86400000L) i.remove();
                sp(c).edit().putString("fired", f.toString()).commit();
                if (!due.isEmpty() && !MainActivity.onScreen) {   /* on screen: the app's own island shows it */
                    if (due.size() > 3) {
                        double tot = 0; List<String> who = new ArrayList<>();
                        for (JSONObject q : due.values()) { tot += q.optDouble("amount", 0); if (who.size() < 3) who.add(q.optString("party")); }
                        notify(c, due.size() + " cheques need attention · AED " + money(tot), String.join(", ", who) + " and " + (due.size() - 3) + " more. Make sure the bank has enough money.", "almadhi-chq-sum", "");
                    } else for (JSONObject q : due.values()) { String[] m = message(q, now); notify(c, m[0], m[1], "almadhi-chq-" + q.optString("id"), q.optString("id")); }
                }
            }
        } catch (Exception e) { Log.w(TAG, "fire", e); }
        schedule(c);
    }

    static String money(double n) { NumberFormat f = NumberFormat.getNumberInstance(Locale.US); f.setMinimumFractionDigits(2); f.setMaximumFractionDigits(2); return f.format(n); }
    static String[] message(JSONObject q, long now) {
        LocalDate date = LocalDate.parse(q.optString("date").substring(0, 10)), today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate();
        long n = ChronoUnit.DAYS.between(today, date);
        String head = n < -1 ? "Cheque overdue by " + (-n) + " days" : n < 0 ? "Cheque overdue by 1 day" : n == 0 ? "Cheque due today" : n == 1 ? "Cheque due tomorrow" : "Cheque due in " + n + " days";
        String party = q.optString("party"), no = q.optString("chequeNo");
        return new String[]{ head + " · AED " + money(q.optDouble("amount", 0)), (party.isEmpty() ? "—" : party) + " · Cheque #" + (no.isEmpty() ? "—" : no) + " · " + date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)) + ". Make sure the bank has enough money." };
    }

    static void channel(Context c) {
        NotificationChannel ch = new NotificationChannel(CH, "Cheque reminders", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("Tells you when a cheque is due"); ch.enableVibration(true); ch.setVibrationPattern(new long[]{0, 400, 150, 400, 150, 800}); ch.setShowBadge(true);
        c.getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }
    static void notify(Context c, String title, String body, String tag, String chq) {
        channel(c);
        boolean one = chq != null && !chq.isEmpty();
        Notification.Builder b = new Notification.Builder(c, CH).setSmallIcon(R.drawable.ic_stat).setColor(0xFFE8501A).setContentTitle(title).setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body)).setAutoCancel(true).setCategory(Notification.CATEGORY_REMINDER).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(open(c, tag, chq, false));
        if (one) b.addAction(new Notification.Action.Builder((Icon) null, "Mark as cleared", open(c, tag, chq, true)).build());
        b.addAction(new Notification.Action.Builder((Icon) null, "Open", open(c, tag, chq, false)).build());
        try { c.getSystemService(NotificationManager.class).notify(tag, 1, b.build()); } catch (SecurityException e) { Log.w(TAG, "no permission"); }
    }
    private static PendingIntent open(Context c, String tag, String chq, boolean clear) {
        Uri.Builder u = new Uri.Builder().scheme("amnexus").authority("open").appendQueryParameter("hash", "#cheques").appendQueryParameter("tag", tag);
        if (chq != null && !chq.isEmpty()) u.appendQueryParameter("chq", chq);
        if (clear) u.appendQueryParameter("clear", "1");
        Intent i = new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW).setData(u.build()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /* ── fresh cheque list from Firebase (read only, with the signed-in account) ── */
    static void job(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js.getPendingJob(1) != null) return;
        js.schedule(new JobInfo.Builder(1, new ComponentName(c, SyncJob.class)).setPeriodic(3 * 3600000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build());
    }
    static boolean refresh(Context c) {
        try {
            String as = sp(c).getString("auth", ""); if (as.isEmpty()) return false;
            JSONObject a = new JSONObject(as);
            HttpURLConnection h = conn(Hooks.token("https://securetoken.googleapis.com/v1/token?key=" + a.getString("key")));
            h.setRequestMethod("POST"); h.setDoOutput(true); h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            try (OutputStream o = h.getOutputStream()) { o.write(("grant_type=refresh_token&refresh_token=" + java.net.URLEncoder.encode(a.getString("rt"), "UTF-8")).getBytes(StandardCharsets.UTF_8)); }
            int code = h.getResponseCode();
            if (code == 400 || code == 403) { sp(c).edit().remove("auth").apply(); Log.i(TAG, "sign-in no longer valid"); return false; }
            if (code != 200) return false;
            JSONObject t = new JSONObject(WebStore.str(h.getInputStream()));
            String rt = t.optString("refresh_token"); if (!rt.isEmpty() && !rt.equals(a.optString("rt"))) { a.put("rt", rt); sp(c).edit().putString("auth", a.toString()).apply(); }
            HttpURLConnection g = conn(Hooks.db(a.getString("db") + "/almadhi/cheques.json") + (Hooks.db(a.getString("db") + "/almadhi/cheques.json").contains("?") ? "&" : "?") + "auth=" + t.getString("id_token"));
            if (g.getResponseCode() != 200) return false;
            String body = WebStore.str(g.getInputStream()).trim();
            JSONArray list = new JSONArray();
            Object root = new org.json.JSONTokener(body).nextValue();
            if (root instanceof JSONObject) { JSONObject o = (JSONObject) root; for (Iterator<String> i = o.keys(); i.hasNext(); ) { String k = i.next(); pend(list, o.optJSONObject(k), k); } }
            else if (root instanceof JSONArray) { JSONArray o = (JSONArray) root; for (int i = 0; i < o.length(); i++) pend(list, o.optJSONObject(i), String.valueOf(i)); }
            synchronized (Reminders.class) {
                if (!sp(c).contains("data")) return false;   /* signed out meanwhile */
                JSONObject d = data(c); d.put("cheques", list); sp(c).edit().putString("data", d.toString()).putLong("checked", System.currentTimeMillis()).commit();
            }
            Log.i(TAG, "cheque list refreshed: " + list.length() + " pending");
            return true;
        } catch (Exception e) { Log.i(TAG, "refresh: " + e); return false; }
    }
    private static void pend(JSONArray out, JSONObject q, String k) throws Exception {
        if (q == null || q.optBoolean("cleared") || q.optString("date").length() < 10) return;
        out.put(new JSONObject().put("id", q.optString("id", k)).put("party", q.optString("party")).put("chequeNo", q.optString("chequeNo")).put("amount", q.optDouble("amount", 0)).put("date", q.optString("date")));
    }
    private static HttpURLConnection conn(String u) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection(); h.setConnectTimeout(4000); h.setReadTimeout(5000); h.setRequestProperty("Referer", WebStore.START); return h;
    }
}
