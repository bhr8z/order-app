package com.orderapp.waiter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;

/**
 * سرویس پس‌زمینه‌ی اعلان: هر ۳ ثانیه وضعیت سرور رو می‌خونه و برای رویدادهای جدید اعلان (حتی روی قفل‌صفحه) می‌ده.
 * لایه‌های محکم‌کاری: سرویس Foreground + قفل CPU، شروع مجدد (START_STICKY + نگهبان + بعد از ریستارت)،
 * یادآوری رویدادهای از دست‌رفته بعد از قطعی، و هشدار وقتی اتصال به سرور قطع بشه.
 */
public class PollService extends Service {

    static final String CH_SVC = "svc";
    static final String CH_ORD = "orders_v1";
    static final String CH_ALERT = "alerts_v1";
    private static final long MAX_AGE_SEC = 15 * 60;       // رویدادهای قدیمی‌تر از ۱۵ دقیقه اعلان نمی‌شن

    private volatile boolean running = false;
    private Thread th;
    private NotificationManager nm;
    private PowerManager.WakeLock cpu;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    static void ensureChannels(Context c) {
        NotificationManager m = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        m.createNotificationChannel(new NotificationChannel(CH_SVC, "اتصال برنامه", NotificationManager.IMPORTANCE_LOW));

        AudioAttributes aa = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();

        NotificationChannel ord = new NotificationChannel(CH_ORD, "سفارش‌ها", NotificationManager.IMPORTANCE_HIGH);
        ord.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        ord.enableVibration(true);
        ord.setVibrationPattern(new long[]{0, 400, 200, 400});
        ord.enableLights(true);
        ord.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), aa);
        m.createNotificationChannel(ord);

        NotificationChannel al = new NotificationChannel(CH_ALERT, "هشدار اتصال", NotificationManager.IMPORTANCE_HIGH);
        al.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        al.enableVibration(true);
        al.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), aa);
        m.createNotificationChannel(al);
    }

    private static PendingIntent openApp(Context c) {
        return PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** وقتی اندروید اجازه‌ی شروع خودکار سرویس رو نداد، از کاربر می‌خوایم برنامه رو باز کنه. */
    static void warnOpenApp(Context c) {
        try {
            ensureChannels(c);
            Notification n = new Notification.Builder(c, CH_ALERT)
                    .setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle("اعلان‌های سفارش فعال نیست")
                    .setContentText("برنامه‌ی میزها رو یک بار باز کن تا اعلان‌ها دوباره فعال بشه")
                    .setContentIntent(openApp(c))
                    .setAutoCancel(true)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .build();
            ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).notify(3, n);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        ensureChannels(this);
    }

    @SuppressWarnings("WakelockTimeout")
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = statusNote("در حال اتصال...");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);
        }
        if (cpu == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "orders:cpu");
            cpu.setReferenceCounted(false);
            cpu.acquire();                                   // CPU موقع خاموش بودن صفحه هم بیدار می‌مونه
        }
        WatchdogReceiver.schedule(this, 5 * 60 * 1000);

        if (intent != null && "TEST".equals(intent.getAction())) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(8000);
                    } catch (InterruptedException ignored) {
                    }
                    note(999, "🔔 اعلان آزمایشی", "اگه این رو روی قفل‌صفحه می‌بینی، اعلان‌ها درست کار می‌کنن");
                }
            }, "test").start();
        }

        if (th == null || !th.isAlive()) {
            running = true;
            th = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "poll");
            th.start();
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        WatchdogReceiver.schedule(this, 3000);               // اگه برنامه از لیست اخیر پاک شد، زود دوباره بالا بیا
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (th != null) th.interrupt();
        if (cpu != null && cpu.isHeld()) cpu.release();
        super.onDestroy();
    }

    private Notification statusNote(String text) {
        return new Notification.Builder(this, CH_SVC)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("برنامه‌ی میزها")
                .setContentText(text)
                .setContentIntent(openApp(this))
                .setOngoing(true)
                .build();
    }

    private void note(int nid, String title, String text) {
        Notification n = new Notification.Builder(this, CH_ORD)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp(this))
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build();
        nm.notify(nid, n);
        wake();
    }

    /** اگه صفحه خاموشه، چند ثانیه روشنش می‌کنه تا اعلان دیده بشه. */
    @SuppressWarnings("deprecation")
    private void wake() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (!pm.isInteractive()) {
                PowerManager.WakeLock w = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "orders:wake");
                w.acquire(4000);
            }
        } catch (Exception ignored) {
        }
    }

    private String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(5000);
        try {
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private void loop() {
        SharedPreferences p0 = getSharedPreferences("cfg", MODE_PRIVATE);
        long lastSeq = p0.getLong("lastSeq", -1);            // بعد از قطعی/ریستارت، از همین‌جا ادامه می‌دیم
        String lastBase = p0.getString("lastBase", "");
        HashSet<String> knownBills = null;
        boolean ok = true;
        boolean first = true;
        boolean alerted = false;
        int fails = 0;
        long lastSavedOk = 0;

        while (running) {
            SharedPreferences p = getSharedPreferences("cfg", MODE_PRIVATE);
            if (!p.getBoolean("svcOn", true)) {              // کاربر سرویس رو خاموش کرده
                WatchdogReceiver.cancel(this);
                stopSelf();
                return;
            }
            String base = MainActivity.baseOf(p);
            try {
                if (base.isEmpty()) throw new Exception("no address");
                if (!base.equals(lastBase)) {
                    lastBase = base;
                    lastSeq = -1;
                    knownBills = null;
                }
                JSONObject s = new JSONObject(get(base + "/api/state"));
                long seq = s.getLong("seq");
                double serverNow = s.optDouble("now", 0);
                JSONArray ev = s.getJSONArray("events");
                JSONArray bl = s.optJSONArray("bills");

                if (lastSeq < 0 || seq < lastSeq) {
                    lastSeq = seq;                           // اولین بار: فقط نقطه‌ی شروع رو یادداشت کن
                } else {
                    for (int i = 0; i < ev.length(); i++) {
                        JSONObject e = ev.getJSONObject(i);
                        long id = e.getLong("id");
                        if (id <= lastSeq) continue;
                        double et = e.optDouble("t", 0);
                        if (et > 0 && serverNow > 0 && serverNow - et > MAX_AGE_SEC) continue;   // قدیمی
                        String type = e.optString("type");
                        String table = e.optString("table");
                        String text = e.optString("text");
                        int nid = 1000 + (int) (id % 100000);
                        if (type.equals("new") && p.getBoolean("nNew", false)) {
                            note(nid, "🆕 سفارش جدید — میز " + table, text);
                        } else if (type.equals("ready") && p.getBoolean("nReady", true)) {
                            note(nid, "✅ سفارش آماده شد — میز " + table, text);
                        }
                    }
                    lastSeq = Math.max(lastSeq, seq);
                }
                p.edit().putLong("lastSeq", lastSeq).putString("lastBase", base).apply();

                HashSet<String> cur = new HashSet<String>();
                if (bl != null) {
                    for (int i = 0; i < bl.length(); i++) {
                        JSONObject b = bl.getJSONObject(i);
                        String bid = b.getString("id");
                        cur.add(bid);
                        if (knownBills != null && !knownBills.contains(bid) && p.getBoolean("nCash", false)) {
                            note(200000 + (bid.hashCode() & 0xffff),
                                    "💰 میز " + b.optString("table") + " تحویل شد", "منتظر صدور فاکتور و پرداخت");
                        }
                    }
                }
                knownBills = cur;

                if (!ok || first) nm.notify(1, statusNote("متصل ✓"));
                if (alerted) {
                    nm.cancel(2);
                    alerted = false;
                }
                ok = true;
                first = false;
                fails = 0;
                long now = System.currentTimeMillis();
                if (now - lastSavedOk > 30000) {
                    p.edit().putLong("lastOk", now).apply();
                    lastSavedOk = now;
                }
            } catch (Exception e) {
                fails++;
                if ((ok || first) && fails >= 3) {
                    nm.notify(1, statusNote("اتصال به سرور برقرار نیست..."));
                    ok = false;
                    first = false;
                }
                if (fails >= 20 && !alerted && !base.isEmpty()) {   // حدود ۱ دقیقه قطع بودن
                    alerted = true;
                    Notification n = new Notification.Builder(this, CH_ALERT)
                            .setSmallIcon(android.R.drawable.stat_sys_warning)
                            .setContentTitle("اتصال به سرور قطع است")
                            .setContentText("اعلان سفارش‌ها نمی‌رسه. کامپیوتر، Wi-Fi و VPN رو چک کن.")
                            .setContentIntent(openApp(this))
                            .setVisibility(Notification.VISIBILITY_PUBLIC)
                            .build();
                    nm.notify(2, n);
                    wake();
                }
            }
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ie) {
                return;
            }
        }
    }
}
