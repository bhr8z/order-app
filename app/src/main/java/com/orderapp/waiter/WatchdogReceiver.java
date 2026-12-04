package com.orderapp.waiter;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** نگهبان: هر ۵ دقیقه چک می‌کنه سرویس اعلان زنده باشه و اگه کشته شده بود دوباره راهش بندازه. */
public class WatchdogReceiver extends BroadcastReceiver {

    private static PendingIntent pending(Context c) {
        return PendingIntent.getBroadcast(c, 77, new Intent(c, WatchdogReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void schedule(Context c, long delayMs) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + delayMs, pending(c));
        } catch (Exception ignored) {
        }
    }

    static void cancel(Context c) {
        try {
            ((AlarmManager) c.getSystemService(Context.ALARM_SERVICE)).cancel(pending(c));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onReceive(Context c, Intent i) {
        SharedPreferences p = c.getSharedPreferences("cfg", Context.MODE_PRIVATE);
        if (MainActivity.baseOf(p).isEmpty() || !p.getBoolean("svcOn", true)) return;
        schedule(c, 5 * 60 * 1000);
        try {
            c.startForegroundService(new Intent(c, PollService.class));
        } catch (Exception e) {
            PollService.warnOpenApp(c);
        }
    }
}
