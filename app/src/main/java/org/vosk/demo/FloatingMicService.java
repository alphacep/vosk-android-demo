package org.vosk.demo;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.core.app.NotificationCompat;
import ai.moonshine.voice.MicTranscriber;

public class FloatingMicService extends Service {
    private WindowManager wm;
    private View floatView;
    private TextView micBtn, badge;
    private MicTranscriber mic;
    private volatile boolean isListening = false;
    private final StringBuilder sessionText = new StringBuilder();

    @Override
    public void onCreate() {
        super.onCreate();
        startNotification();
        initFloatingPill();
        initMoonshine();
    }

    private void startNotification() {
        String chId = "vv_floating_ch";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(chId, "Floating Mic", NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        Notification n = new NotificationCompat.Builder(this, chId)
            .setContentTitle("VoiceVault Floating Mic")
            .setContentText("Tap overlay pill anywhere to dictate")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build();
        startForeground(101, n);
    }

    private void initFloatingPill() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        int layoutType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O 
            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY 
            : WindowManager.LayoutParams.TYPE_PHONE;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 20; lp.y = 200;

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setPadding(10, 10, 10, 10);

        micBtn = new TextView(this);
        micBtn.setText(" 🎙️ ");
        micBtn.setTextSize(22);
        micBtn.setBackgroundColor(Color.parseColor("#1a1e2d"));
        micBtn.setPadding(20, 20, 20, 20);

        badge = new TextView(this);
        badge.setTextSize(12);
        badge.setTextColor(Color.WHITE);
        badge.setBackgroundColor(Color.parseColor("#090b10"));
        badge.setPadding(12, 12, 12, 12);
        badge.setVisibility(View.GONE);

        layout.addView(micBtn);
        layout.addView(badge);
        floatView = layout;

        // Draggable Touch Physics
        floatView.setOnTouchListener(new View.OnTouchListener() {
            private int initialX, initialY;
            private float initialTouchX, initialTouchY;
            private boolean isClick = false;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initialX = lp.x; initialY = lp.y;
                        initialTouchX = event.getRawX(); initialTouchY = event.getRawY();
                        isClick = true;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(event.getRawX() - initialTouchX) > 10 || Math.abs(event.getRawY() - initialTouchY) > 10) isClick = false;
                        lp.x = initialX + (int) (event.getRawX() - initialTouchX);
                        lp.y = initialY + (int) (event.getRawY() - initialTouchY);
                        wm.updateViewLayout(floatView, lp);
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (isClick) toggleListening();
                        return true;
                }
                return false;
            }
        });

        wm.addView(floatView, lp);
    }

    private void initMoonshine() {
        mic = new MicTranscriber(this)
            .onText(t -> new Handler(Looper.getMainLooper()).post(() -> {
                badge.setVisibility(View.VISIBLE);
                badge.setText(clean(t));
            }))
            .onLine(l -> new Handler(Looper.getMainLooper()).post(() -> {
                String c = clean(l.text);
                if (!c.isEmpty()) {
                    if (sessionText.length() > 0) sessionText.append(" ");
                    sessionText.append(c);
                }
            }));
        new Thread(() -> {
            try { mic.load(); } catch (Exception ignored) {}
        }).start();
    }

    private void toggleListening() {
        if (isListening) {
            isListening = false;
            micBtn.setBackgroundColor(Color.parseColor("#1a1e2d"));
            badge.setVisibility(View.GONE);
            try { mic.stop(); } catch (Exception ignored) {}
            String result = sessionText.toString().trim();
            if (!result.isEmpty()) {
                ClipboardManager cb = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cb.setPrimaryClip(ClipData.newPlainText("VoiceVault", result));
                Toast.makeText(this, "Copied to Clipboard! Ready to paste.", Toast.LENGTH_SHORT).show();
            }
            sessionText.setLength(0);
        } else {
            isListening = true;
            micBtn.setBackgroundColor(Color.parseColor("#ef4444")); // Red when recording
            sessionText.setLength(0);
            new Thread(() -> {
                try { mic.start(); } catch (Exception ignored) {}
            }).start();
        }
    }

    private String clean(String raw) {
        if (raw == null) return "";
        return raw.trim()
            .replaceAll("(?i)\\b(comma|karma|carma|calmer|coma)\\b", ",")
            .replaceAll("(?i)\\b(period|full stop)\\b", ".")
            .replaceAll("(?i)\\b(question mark)\\b", "?")
            .replaceAll("(?i)\\b(new line)\\b", "\n")
            .replaceAll("(?i)\\b(uh+|um+|erm+)\\b", "")
            .replaceAll(" +([.,?])", "$1").replaceAll(" +", " ").trim();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (floatView != null && wm != null) wm.removeView(floatView);
        if (mic != null) try { mic.stop(); } catch (Exception ignored) {}
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
