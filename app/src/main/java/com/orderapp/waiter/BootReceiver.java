package com.orderapp.waiter;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** بعد از روشن شدن گوشی (یا آپدیت برنامه) سرویس اعلان رو خودکار دوباره راه می‌اندازه. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        SharedPreferences p = c.getSharedPreferences("cfg", Context.MODE_PRIVATE);
        if (MainActivity.baseOf(p).isEmpty() || !p.getBoolean("svcOn", true)) return;
        WatchdogReceiver.schedule(c, 60 * 1000);          // اگه شروع مستقیم نشد، نگهبان بعداً دوباره تلاش می‌کنه
        try {
            c.startForegroundService(new Intent(c, PollService.class));
        } catch (Exception e) {
            PollService.warnOpenApp(c);
        }
    }
}
