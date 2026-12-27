package com.almadhi.nexus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Alarm rang, phone restarted, app updated, clock changed. */
public class ReminderReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        final String a = String.valueOf(i.getAction());
        final Context x = c.getApplicationContext();
        if (Reminders.ACT_TEST.equals(a)) { Reminders.notify(x, "Test from am. nexus", "Notifications reach this phone even when the app is closed. You can close this.", "almadhi-test", ""); return; }
        final PendingResult r = goAsync();
        new Thread(() -> {
            try { if (Reminders.ACT_FIRE.equals(a)) Reminders.refresh(x); Reminders.fire(x); Reminders.job(x); } finally { r.finish(); }
        }).start();
    }
}
