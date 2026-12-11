package com.klencod.tvmanagercomplete;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;

public class MainActivity extends Activity {

    private TextView tvCityTitle, tvPrayerTimes, tvNextPrayer, tvStatus;
    private EditText etTvIp, etTextToSend;
    private SharedPreferences prefs;

    private String currentCityApi = "Buraydah";
    private String currentCityArabic = "القصيم (بريدة)";
    private String latestPrayerSummary = "Fajr 05:17 | Dhuhr 11:57 | Asr 14:54 | Maghrib 17:13 | Isha 18:43";

    private final String[] prayerNames = {"الفجر", "الشروق", "الظهر", "العصر", "المغرب", "العشاء"};
    private final int[] prayerMinutesFromMidnight = new int[6];
    private boolean timingsLoaded = false;

    private final Handler countdownHandler = new Handler(Looper.getMainLooper());
    private final Runnable countdownRunnable = new Runnable() {
        @Override
        public void run() {
            updateNextPrayerCountdown();
            countdownHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvCityTitle = findViewById(R.id.tvCityTitle);
        tvPrayerTimes = findViewById(R.id.tvPrayerTimes);
        tvNextPrayer = findViewById(R.id.tvNextPrayer);
        tvStatus = findViewById(R.id.tvStatus);
        etTvIp = findViewById(R.id.etTvIp);
        etTextToSend = findViewById(R.id.etTextToSend);

        prefs = getSharedPreferences("TVManagerCompletePrefs", MODE_PRIVATE);
        etTvIp.setText(prefs.getString("tv_ip", ""));
        currentCityApi = prefs.getString("city_api", "Buraydah");
        currentCityArabic = prefs.getString("city_ar", "القصيم (بريدة)");
        tvCityTitle.setText("مواقيت الصلاة - " + currentCityArabic);

        findViewById(R.id.btnRefreshPrayer).setOnClickListener(v -> fetchPrayerTimes());
        findViewById(R.id.btnCityBuraidah).setOnClickListener(v -> selectCity("Buraydah", "القصيم (بريدة)"));
        findViewById(R.id.btnCityRiyadh).setOnClickListener(v -> selectCity("Riyadh", "الرياض"));
        findViewById(R.id.btnCityMakkah).setOnClickListener(v -> selectCity("Makkah", "مكة المكرمة"));

        fetchPrayerTimes();
        countdownHandler.post(countdownRunnable);

        findViewById(R.id.btnTestConnection).setOnClickListener(v -> {
            String ip = getValidIp();
            if (ip == null) {
                Toast.makeText(this, "أدخل IP التلفزيون أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            sendAdbShellCommand(ip, "echo connected", "فحص الاتصال بالتلفزيون");
        });

        findViewById(R.id.btnClearText).setOnClickListener(v -> etTextToSend.setText(""));

        findViewById(R.id.btnSearchAndWrite).setOnClickListener(v -> {
            String ip = getValidIp();
            String text = etTextToSend.getText().toString();
            if (ip == null || text.isEmpty()) {
                Toast.makeText(this, "أدخل IP التلفزيون والنص أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            String escaped = escapeForAdbInput(text);
            sendMultipleAdbCommands(ip, new String[]{
                "input keyevent 84",
                "sleep 1",
                "input text \"" + escaped + "\""
            }, "فتح البحث وكتابة النص");
        });

        findViewById(R.id.btnSendText).setOnClickListener(v -> {
            String ip = getValidIp();
            String text = etTextToSend.getText().toString();
            if (ip == null || text.isEmpty()) {
                Toast.makeText(this, "أدخل IP التلفزيون والنص أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            String escaped = escapeForAdbInput(text);
            sendAdbShellCommand(ip, "input text \"" + escaped + "\"", "إرسال النص");
        });

        findViewById(R.id.btnSendArabic).setOnClickListener(v -> {
            String text = etTextToSend.getText().toString();
            if (text.isEmpty()) {
                Toast.makeText(this, "اكتب النص العربي أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("TV_AR", text));
            }
            String ip = getValidIp();
            if (ip != null) {
                String b64 = Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                sendAdbShellCommand(ip, "am broadcast -a ADB_INPUT_B64 --es msg \"" + b64 + "\"", "نسخ وإرسال النص العربي");
            } else {
                tvStatus.setText("الحالة: تم نسخ النص للحافظة ✓");
            }
        });

        // إيقاف تطبيقات الخلفية وتقليل استهلاك الرام والعمليات الخلفية على التلفزيون
        findViewById(R.id.btnStopBackground).setOnClickListener(v -> {
            String ip = getValidIp();
            if (ip == null) {
                Toast.makeText(this, "أدخل IP التلفزيون أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            sendMultipleAdbCommands(ip, new String[]{
                "am kill-all",
                "settings put global background_process_limit 2",
                "pm trim-caches 500M"
            }, "إيقاف الخلفية وتقليل العمليات");
        });

        findViewById(R.id.btnCleanTv).setOnClickListener(v -> {
            String ip = getValidIp();
            if (ip == null) {
                Toast.makeText(this, "أدخل IP التلفزيون أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            sendMultipleAdbCommands(ip, new String[]{
                "am kill-all",
                "pm trim-caches 500M"
            }, "تنظيف الرام والكاش");
        });

        // تفعيل الواجهة الأخف (تقليل المؤثرات والأنيميشن + فتح اختيار اللانشر الأخف المتاح)
        findViewById(R.id.btnLightLauncher).setOnClickListener(v -> {
            String ip = getValidIp();
            if (ip == null) {
                Toast.makeText(this, "أدخل IP التلفزيون أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            sendMultipleAdbCommands(ip, new String[]{
                "settings put global window_animation_scale 0.0",
                "settings put global transition_animation_scale 0.0",
                "settings put global animator_duration_scale 0.0",
                "am start -a android.settings.HOME_SETTINGS"
            }, "تفعيل الوضع الأخف وفتح اختيار الواجهة");
        });

        // استعادة إعدادات الواجهة الافتراضية للتلفزيون
        findViewById(R.id.btnRestoreLauncher).setOnClickListener(v -> {
            String ip = getValidIp();
            if (ip == null) {
                Toast.makeText(this, "أدخل IP التلفزيون أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            sendMultipleAdbCommands(ip, new String[]{
                "settings put global window_animation_scale 1.0",
                "settings put global transition_animation_scale 1.0",
                "settings put global animator_duration_scale 1.0",
                "settings put global background_process_limit -1",
                "am start -a android.settings.HOME_SETTINGS"
            }, "استعادة إعدادات الواجهة الافتراضية");
        });

        // إظهار مواقيت الصلاة على شاشة التلفزيون عبر إشعار/تنبيه شاشة أو فتحها
        findViewById(R.id.btnShowPrayerOnTv).setOnClickListener(v -> {
            String ip = getValidIp();
            if (ip == null) {
                Toast.makeText(this, "أدخل IP التلفزيون أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            String safeMsg = escapeForAdbInput("Prayer Times (" + currentCityApi + "): " + latestPrayerSummary);
            sendAdbShellCommand(ip,
                "cmd notification post -S bigtext -t 'Prayer Times' 'prayer_tag' \"" + latestPrayerSummary + "\"",
                "إظهار مواقيت الصلاة على التلفزيون");
        });

        findViewById(R.id.btnUp).setOnClickListener(v -> sendKey(19, "أعلى"));
        findViewById(R.id.btnDown).setOnClickListener(v -> sendKey(20, "أسفل"));
        findViewById(R.id.btnLeft).setOnClickListener(v -> sendKey(21, "يسار"));
        findViewById(R.id.btnRight).setOnClickListener(v -> sendKey(22, "يمين"));
        findViewById(R.id.btnOk).setOnClickListener(v -> sendKey(66, "موافق / بحث"));
        findViewById(R.id.btnBack).setOnClickListener(v -> sendKey(4, "رجوع"));
        findViewById(R.id.btnHome).setOnClickListener(v -> sendKey(3, "الرئيسية"));
        findViewById(R.id.btnBackspace).setOnClickListener(v -> sendKey(67, "مسح حرف"));
        findViewById(R.id.btnVolDown).setOnClickListener(v -> sendKey(25, "خفض الصوت"));
        findViewById(R.id.btnVolUp).setOnClickListener(v -> sendKey(24, "رفع الصوت"));

        findViewById(R.id.btnOpenYouTube).setOnClickListener(v -> {
            String ip = getValidIp();
            if (ip == null) {
                Toast.makeText(this, "أدخل IP التلفزيون أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            sendAdbShellCommand(ip, "monkey -p com.google.android.youtube.tv -c android.intent.category.LEANBACK_LAUNCHER 1", "فتح يوتيوب");
        });

        findViewById(R.id.btnOpenSettings).setOnClickListener(v -> {
            String ip = getValidIp();
            if (ip == null) {
                Toast.makeText(this, "أدخل IP التلفزيون أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            sendAdbShellCommand(ip, "am start -a android.settings.SETTINGS", "فتح إعدادات التلفزيون");
        });
    }

    private String escapeForAdbInput(String raw) {
        return raw.replace("\\", "\\\\")
                  .replace("\"", "\\\"")
                  .replace("$", "\\$")
                  .replace("`", "\\`")
                  .replace(" ", "%s");
    }

    private void selectCity(String apiName, String arabicName) {
        currentCityApi = apiName;
        currentCityArabic = arabicName;
        prefs.edit().putString("city_api", apiName).putString("city_ar", arabicName).apply();
        tvCityTitle.setText("مواقيت الصلاة - " + arabicName);
        fetchPrayerTimes();
    }

    private String getValidIp() {
        String ip = etTvIp.getText().toString().trim();
        if (ip.isEmpty()) return null;
        prefs.edit().putString("tv_ip", ip).apply();
        return ip;
    }

    private void sendKey(int keyCode, String label) {
        String ip = getValidIp();
        if (ip == null) {
            Toast.makeText(this, "أدخل IP التلفزيون أولاً", Toast.LENGTH_SHORT).show();
            return;
        }
        sendAdbShellCommand(ip, "input keyevent " + keyCode, label);
    }

    private void fetchPrayerTimes() {
        runOnUiThread(() -> tvNextPrayer.setText("الصلاة القادمة: جاري التحديث..."));
        new Thread(() -> {
            try {
                String apiUrl = "https://api.aladhan.com/v1/timingsByCity?city=" + currentCityApi
                        + "&country=Saudi%20Arabia&method=4&t=" + System.currentTimeMillis();
                URL url = new URL(apiUrl);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setUseCaches(false);
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);

                BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                StringBuilder response = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    response.append(line);
                }
                reader.close();

                JSONObject json = new JSONObject(response.toString());
                JSONObject timings = json.getJSONObject("data").getJSONObject("timings");

                String fajr = cleanTime(timings.getString("Fajr"));
                String sunrise = cleanTime(timings.getString("Sunrise"));
                String dhuhr = cleanTime(timings.getString("Dhuhr"));
                String asr = cleanTime(timings.getString("Asr"));
                String maghrib = cleanTime(timings.getString("Maghrib"));
                String isha = cleanTime(timings.getString("Isha"));

                latestPrayerSummary = "Fajr " + fajr + " | Dhuhr " + dhuhr + " | Asr " + asr + " | Maghrib " + maghrib + " | Isha " + isha;

                String[] times = {fajr, sunrise, dhuhr, asr, maghrib, isha};
                for (int i = 0; i < times.length; i++) {
                    prayerMinutesFromMidnight[i] = parseTimeToMinutes(times[i]);
                }
                timingsLoaded = true;

                String formatted = "الفجر: " + fajr + "   |   " +
                                   "الشروق: " + sunrise + "\n" +
                                   "الظهر: " + dhuhr + "   |   " +
                                   "العصر: " + asr + "\n" +
                                   "المغرب: " + maghrib + "   |   " +
                                   "العشاء: " + isha;

                runOnUiThread(() -> {
                    tvPrayerTimes.setText(formatted);
                    updateNextPrayerCountdown();
                });

            } catch (Exception e) {
                runOnUiThread(() -> {
                    tvPrayerTimes.setText("تعذر جلب المواقيت. تأكد من الاتصال بالإنترنت.");
                    tvNextPrayer.setText("الصلاة القادمة: تعذر التحديث");
                });
            }
        }).start();
    }

    private String cleanTime(String raw) {
        if (raw == null) return "00:00";
        String part = raw.split(" ")[0].trim();
        return part.length() >= 5 ? part.substring(0, 5) : part;
    }

    private int parseTimeToMinutes(String hhmm) {
        try {
            String[] parts = hhmm.split(":");
            int h = Integer.parseInt(parts[0].trim());
            int m = Integer.parseInt(parts[1].trim());
            return h * 60 + m;
        } catch (Exception e) {
            return 0;
        }
    }

    private void updateNextPrayerCountdown() {
        if (!timingsLoaded) return;

        Calendar now = Calendar.getInstance();
        int currentSecondsOfDay = now.get(Calendar.HOUR_OF_DAY) * 3600
                + now.get(Calendar.MINUTE) * 60
                + now.get(Calendar.SECOND);

        for (int i = 0; i < prayerMinutesFromMidnight.length; i++) {
            int pSec = prayerMinutesFromMidnight[i] * 60;
            if (pSec > currentSecondsOfDay) {
                int diff = pSec - currentSecondsOfDay;
                tvNextPrayer.setText("الصلاة القادمة: " + prayerNames[i] + " — متبقي " + formatDuration(diff));
                return;
            }
        }

        int diffToFajrTomorrow = (24 * 3600 - currentSecondsOfDay) + (prayerMinutesFromMidnight[0] * 60);
        tvNextPrayer.setText("الصلاة القادمة: الفجر — متبقي " + formatDuration(diffToFajrTomorrow));
    }

    private String formatDuration(int totalSeconds) {
        int hours = totalSeconds / 3600;
        int minutes = (totalSeconds % 3600) / 60;
        int seconds = totalSeconds % 60;
        return String.format("%02d:%02d:%02d", hours, minutes, seconds);
    }

    private void sendAdbShellCommand(String ip, String shellCommand, String label) {
        sendMultipleAdbCommands(ip, new String[]{shellCommand}, label);
    }

    private void sendMultipleAdbCommands(String ip, String[] commands, String label) {
        runOnUiThread(() -> tvStatus.setText("الحالة: جاري تنفيذ (" + label + ")..."));
        new Thread(() -> {
            try (Socket socket = new Socket(ip, 5555)) {
                socket.setSoTimeout(4500);
                OutputStream out = socket.getOutputStream();

                byte[] banner = "host::\0".getBytes(StandardCharsets.UTF_8);
                out.write(buildAdbPacket(0x4e584e43, 0x01000000, 4096, banner));
                out.flush();
                Thread.sleep(200);

                String joined = String.join(" && ", commands);
                byte[] cmdBytes = ("shell:" + joined + "\0").getBytes(StandardCharsets.UTF_8);
                out.write(buildAdbPacket(0x4e45504f, 1, 0, cmdBytes));
                out.flush();
                Thread.sleep(300);

                runOnUiThread(() -> tvStatus.setText("الحالة: تم (" + label + ") بنجاح ✓"));
            } catch (Exception e) {
                runOnUiThread(() -> tvStatus.setText("تعذر الاتصال بـ " + ip + " (تأكد من تصحيح الشبكة)"));
            }
        }).start();
    }

    private byte[] buildAdbPacket(int command, int arg0, int arg1, byte[] data) {
        int checksum = 0;
        for (byte b : data) {
            checksum += (b & 0xFF);
        }
        ByteBuffer buffer = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(command);
        buffer.putInt(arg0);
        buffer.putInt(arg1);
        buffer.putInt(data.length);
        buffer.putInt(checksum);
        buffer.putInt(command ^ 0xFFFFFFFF);
        buffer.put(data);
        return buffer.array();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        countdownHandler.removeCallbacks(countdownRunnable);
    }
}