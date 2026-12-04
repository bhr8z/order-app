package com.orderapp.waiter;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.print.PrintManager;
import android.provider.Settings;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.URLUtil;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity {

    private WebView web;
    private SharedPreferences prefs;

    // ضبط صدا
    private MediaRecorder recorder;
    private File recFile;
    private long recStartMs;
    private boolean recording = false;

    /** آدرس سرور رو از تنظیمات می‌خونه و مرتب می‌کنه (مثلاً http://192.168.1.5:5000) */
    static String baseOf(SharedPreferences p) {
        String a = p.getString("addr", "").trim();
        String fa = "۰۱۲۳۴۵۶۷۸۹";
        for (int i = 0; i < 10; i++) {
            a = a.replace(fa.charAt(i), (char) ('0' + i));
        }
        if (a.isEmpty()) return "";
        if (!a.startsWith("http")) a = "http://" + a;
        while (a.endsWith("/")) a = a.substring(0, a.length() - 1);
        return a;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("cfg", MODE_PRIVATE);
        getWindow().getDecorView().setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        web = new WebView(this);
        setContentView(web);
        setupWeb();
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        if (baseOf(prefs).isEmpty()) {
            showSettings(true);
        } else {
            go();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!baseOf(prefs).isEmpty()) startSvc(null);
    }

    @Override
    protected void onDestroy() {
        cleanupRecorder();
        super.onDestroy();
    }

    private void startSvc(String action) {
        if (!prefs.getBoolean("svcOn", true)) return;
        try {
            Intent i = new Intent(this, PollService.class);
            if (action != null) i.setAction(action);
            startForegroundService(i);
        } catch (Exception e) {
            Toast.makeText(this, "سرویس اعلان شروع نشد", Toast.LENGTH_SHORT).show();
        }
    }

    private void go() {
        startSvc(null);
        web.loadUrl(baseOf(prefs) + "/");
    }

    private void js(final String code) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) web.evaluateJavascript(code, null);
            }
        });
    }

    // ---------------------------------------------------------------- WebView
    private void setupWeb() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                // چاپ توی WebView کار نمی‌کنه؛ به چاپ خود اندروید وصلش می‌کنیم
                v.evaluateJavascript("window.print=function(){AndroidBridge.print();};", null);
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) showError(v);
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                try {
                    v.destroy();
                } catch (Exception ignored) {
                }
                recreate();
                return true;
            }
        });

        // بدون این، پنجره‌های تأیید (مثل «پرداخت تأیید بشه؟» و «حذف بشه؟») اصلاً نشون داده نمی‌شن
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsConfirm(WebView v, String url, String message, final JsResult r) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("تأیید", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                r.confirm();
                            }
                        })
                        .setNegativeButton("لغو", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                r.cancel();
                            }
                        })
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface d) {
                                r.cancel();
                            }
                        })
                        .show();
                return true;
            }

            @Override
            public boolean onJsAlert(WebView v, String url, String message, final JsResult r) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("باشه", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                r.confirm();
                            }
                        })
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface d) {
                                r.confirm();
                            }
                        })
                        .show();
                return true;
            }
        });

        web.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String ua, String cd, String mime, long len) {
                try {
                    DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
                    r.setMimeType(mime);
                    r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                            URLUtil.guessFileName(url, cd, mime));
                    ((DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE)).enqueue(r);
                    Toast.makeText(MainActivity.this, "فایل در پوشه‌ی Download ذخیره می‌شه", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "دانلود ممکن نشد", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void showError(WebView v) {
        String base = baseOf(prefs);
        String html = "<html dir='rtl'><body style='font-family:sans-serif;text-align:center;padding:30px;font-size:20px'>"
                + "<h2>به سرور وصل نشد</h2>"
                + "<p>مطمئن شو کامپیوتر و برنامه روشنه، گوشی به همون Wi-Fi وصله و VPN خاموشه.</p>"
                + "<p><a href='" + base + "/'>تلاش دوباره</a></p>"
                + "<p>آدرس فعلی: " + base + "</p></body></html>";
        v.loadDataWithBaseURL(base + "/", html, "text/html", "utf-8", null);
    }

    // ---------------------------------------------------------------- پل بین صفحه و اندروید
    private class Bridge {
        @JavascriptInterface
        public void print() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                        pm.print("invoice", web.createPrintDocumentAdapter("invoice"), null);
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "چاپ ممکن نشد", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public boolean hasNativeRec() {
            return true;
        }

        @JavascriptInterface
        public void recStart() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    startRecording();
                }
            });
        }

        @JavascriptInterface
        public void recStop(final String table) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    stopRecording(table);
                }
            });
        }
    }

    // ---------------------------------------------------------------- ضبط و ارسال صدا
    @SuppressWarnings("deprecation")
    private void startRecording() {
        if (recording) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 2);
            js("window.onNativeRecState('ask')");
            return;
        }
        try {
            recFile = new File(getCacheDir(), "rec.m4a");
            recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioEncodingBitRate(48000);
            recorder.setAudioSamplingRate(22050);
            recorder.setOutputFile(recFile.getAbsolutePath());
            recorder.prepare();
            recorder.start();
            recording = true;
            recStartMs = System.currentTimeMillis();
            js("window.onNativeRecState('started')");
        } catch (Exception e) {
            cleanupRecorder();
            js("window.onNativeRecState('error')");
        }
    }

    private void cleanupRecorder() {
        recording = false;
        if (recorder != null) {
            try {
                recorder.release();
            } catch (Exception ignored) {
            }
            recorder = null;
        }
    }

    private void stopRecording(String tableRaw) {
        if (!recording || recorder == null) return;
        int secs = (int) ((System.currentTimeMillis() - recStartMs) / 1000);
        try {
            recorder.stop();
        } catch (RuntimeException e) {
            secs = 0;                                  // ضبط خیلی کوتاه بوده
        }
        cleanupRecorder();
        final File f = recFile;
        if (secs < 1 || f == null || !f.exists() || f.length() == 0) {
            js("window.onNativeVoice('{\"error\":\"short\"}')");
            return;
        }
        final String table = tableRaw.replaceAll("[^0-9]", "");
        final int dur = secs;
        final String base = baseOf(prefs);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String body;
                try {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    FileInputStream fi = new FileInputStream(f);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = fi.read(buf)) > 0) bo.write(buf, 0, n);
                    fi.close();
                    byte[] data = bo.toByteArray();

                    HttpURLConnection c = (HttpURLConnection) new URL(
                            base + "/api/note/voice?table=" + table + "&dur=" + dur).openConnection();
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setConnectTimeout(5000);
                    c.setReadTimeout(20000);
                    c.setRequestProperty("Content-Type", "audio/mp4");
                    c.setFixedLengthStreamingMode(data.length);
                    OutputStream os = c.getOutputStream();
                    os.write(data);
                    os.close();
                    int code = c.getResponseCode();
                    InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                    ByteArrayOutputStream ro = new ByteArrayOutputStream();
                    if (in != null) {
                        while ((n = in.read(buf)) > 0) ro.write(buf, 0, n);
                        in.close();
                    }
                    c.disconnect();
                    body = ro.toString("UTF-8");
                    if (code >= 400 || body.isEmpty()) body = "{\"error\":\"upload\"}";
                } catch (Exception e) {
                    body = "{\"error\":\"upload\"}";
                }
                js("window.onNativeVoice(" + JSONObject.quote(body) + ")");
            }
        }, "upload").start();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 2) {
            boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
            js("window.onNativeRecState('" + (ok ? "granted" : "denied") + "')");
        }
    }

    // ---------------------------------------------------------------- منو
    @Override
    public boolean onCreateOptionsMenu(Menu m) {
        m.add(0, 1, 0, "🍽 میزها");
        m.add(0, 2, 1, "👨‍🍳 آشپزخانه / صندوق");
        m.add(0, 3, 2, "🔄 بارگذاری مجدد");
        m.add(0, 4, 3, "⚙️ تنظیمات و وضعیت اعلان");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem it) {
        String base = baseOf(prefs);
        switch (it.getItemId()) {
            case 1:
                if (!base.isEmpty()) web.loadUrl(base + "/");
                return true;
            case 2:
                if (!base.isEmpty()) web.loadUrl(base + "/kitchen");
                return true;
            case 3:
                web.reload();
                return true;
            case 4:
                showSettings(false);
                return true;
            default:
                return super.onOptionsItemSelected(it);
        }
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    // ---------------------------------------------------------------- تنظیمات و وضعیت
    private CheckBox check(String text, boolean on) {
        CheckBox c = new CheckBox(this);
        c.setText(text);
        c.setChecked(on);
        c.setTextSize(16);
        return c;
    }

    private boolean batteryOk() {
        try {
            return ((PowerManager) getSystemService(POWER_SERVICE)).isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private String statusText() {
        boolean notif = ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).areNotificationsEnabled();
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        long ok = prefs.getLong("lastOk", 0);
        String last = ok == 0 ? "هنوز وصل نشده"
                : new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(ok));
        return (notif ? "✅" : "❌") + " اجازه‌ی نمایش اعلان\n"
                + (batteryOk() ? "✅" : "❌") + " اجازه‌ی کار در پس‌زمینه (باتری)\n"
                + (mic ? "✅" : "⚪") + " اجازه‌ی میکروفون (با اولین ضبط پرسیده می‌شه)\n"
                + "آخرین اتصال موفق به سرور: " + last;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(l);
        return b;
    }

    private void showSettings(final boolean first) {
        int p = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(p, p, p, p);

        TextView hint = new TextView(this);
        hint.setText("آدرس کامپیوتر (همونی که موقع اجرای برنامه نوشته می‌شه):");
        hint.setTextSize(16);
        box.addView(hint);

        final EditText ed = new EditText(this);
        ed.setHint("192.168.1.5:5000");
        ed.setSingleLine(true);
        ed.setText(prefs.getString("addr", ""));
        box.addView(ed);

        TextView t2 = new TextView(this);
        t2.setText("\nروی این گوشی اعلان بده برای:");
        t2.setTextSize(16);
        box.addView(t2);

        final CheckBox cReady = check("✅ آماده شدن سفارش (برای گارسون)", prefs.getBoolean("nReady", true));
        final CheckBox cNew = check("🆕 ثبت سفارش جدید (برای آشپزخونه)", prefs.getBoolean("nNew", false));
        final CheckBox cCash = check("💰 تحویل شدن میز / صندوق", prefs.getBoolean("nCash", false));
        final CheckBox cSvc = check("🔔 سرویس اعلان پس‌زمینه روشن باشه", prefs.getBoolean("svcOn", true));
        box.addView(cReady);
        box.addView(cNew);
        box.addView(cCash);
        box.addView(cSvc);

        TextView t3 = new TextView(this);
        t3.setText("\nوضعیت (همه باید ✅ باشن):");
        t3.setTextSize(16);
        box.addView(t3);
        final TextView status = new TextView(this);
        status.setText(statusText());
        status.setTextSize(15);
        box.addView(status);

        box.addView(button("🔋 اجازه‌ی کار در پس‌زمینه (مهم)", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    try {
                        startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    } catch (Exception e2) {
                        Toast.makeText(MainActivity.this,
                                "از تنظیمات گوشی، باتری برنامه رو روی «بدون محدودیت» بذار", Toast.LENGTH_LONG).show();
                    }
                }
            }
        }));
        box.addView(button("🔔 تنظیمات اعلان‌های برنامه (صدا، قفل‌صفحه)", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "باز نشد", Toast.LENGTH_SHORT).show();
                }
            }
        }));
        box.addView(button("🧪 اعلان آزمایشی (۸ ثانیه بعد؛ صفحه رو قفل کن)", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.edit().putBoolean("svcOn", true).apply();
                startSvc("TEST");
                Toast.makeText(MainActivity.this, "حالا صفحه‌ی گوشی رو قفل کن و ۸ ثانیه صبر کن", Toast.LENGTH_LONG).show();
            }
        }));
        box.addView(button("🔄 به‌روزرسانی وضعیت", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                status.setText(statusText());
            }
        }));

        ScrollView sv = new ScrollView(this);
        sv.addView(box);

        new AlertDialog.Builder(this)
                .setTitle("تنظیمات")
                .setView(sv)
                .setCancelable(!first)
                .setPositiveButton("ذخیره", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        prefs.edit()
                                .putString("addr", ed.getText().toString())
                                .putBoolean("nReady", cReady.isChecked())
                                .putBoolean("nNew", cNew.isChecked())
                                .putBoolean("nCash", cCash.isChecked())
                                .putBoolean("svcOn", cSvc.isChecked())
                                .apply();
                        if (baseOf(prefs).isEmpty()) {
                            Toast.makeText(MainActivity.this, "آدرس رو وارد کن", Toast.LENGTH_SHORT).show();
                            showSettings(first);
                            return;
                        }
                        if (!cSvc.isChecked()) {
                            stopService(new Intent(MainActivity.this, PollService.class));
                            WatchdogReceiver.cancel(MainActivity.this);
                        } else if (!batteryOk()) {
                            try {
                                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception ignored) {
                            }
                        }
                        go();
                    }
                })
                .setNegativeButton(first ? null : "لغو", null)
                .show();
    }
}
