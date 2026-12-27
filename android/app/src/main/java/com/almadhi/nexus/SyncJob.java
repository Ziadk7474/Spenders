package com.almadhi.nexus;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Every few hours: reads the cheque list again so reminders stay right without opening the app. */
public class SyncJob extends JobService {
    @Override public boolean onStartJob(JobParameters p) {
        new Thread(() -> { boolean ok = Reminders.refresh(getApplicationContext()); if (ok) Reminders.fire(getApplicationContext()); jobFinished(p, false); }).start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters p) { return false; }
}
