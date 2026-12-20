package org.vosk.demo;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.core.app.NotificationCompat;

public class FloatingMicService extends Service {
    private WindowManager wm;
    private View floatView;
    private TextView micBtn, badge;
    private int touchSlop;

    @Override
    public void onCreate() {
        super.onCreate();
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        startNotification();
        initFloatingPill();

        // Listen to state changes from the engine
        VoskActivity.setEngineListener(new VoskActivity.EngineListener() {
            @Override
            public void onStateChanged(boolean listening) {
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (micBtn != null) {
                        micBtn.setBackgroundColor(Color.parseColor(listening ? "#ef4444" : "#1a1e2d"));
                    }
                    if (!listening && badge != null) {
                        badge.setVisibility(View.GONE);
                    }
                });
            }

            @Override
            public void onPartialText(String live) {
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (badge != null && VoskActivity.isRecording()) {
                        badge.setVisibility(View.VISIBLE);
                        badge.setText(live.length() > 20 ? "..." + live.substring(live.length() - 20) : live);
                    }
                });
            }
        });
    }

    private void startNotification() {
        String chId = "vv_floating_ch";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(chId, "Floating Mic", NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        Notification n = new NotificationCompat.Builder(this, chId)
            .setContentTitle("VoiceVault Floating Mic")
            .setContentText("Tap overlay pill to dictate over any app")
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
        lp.x = 20; lp.y = 250;

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setPadding(8, 8, 8, 8);

        micBtn = new TextView(this);
        micBtn.setText(" 🎙️ ");
        micBtn.setTextSize(20);
        micBtn.setBackgroundColor(Color.parseColor(VoskActivity.isRecording() ? "#ef4444" : "#1a1e2d"));
        micBtn.setPadding(16, 16, 16, 16);

        badge = new TextView(this);
        badge.setTextSize(11);
        badge.setTextColor(Color.WHITE);
        badge.setBackgroundColor(Color.parseColor("#090b10"));
        badge.setPadding(10, 10, 10, 10);
        badge.setVisibility(View.GONE);

        layout.addView(micBtn);
        layout.addView(badge);
        floatView = layout;

        floatView.setOnTouchListener(new View.OnTouchListener() {
            private int initialX, initialY;
            private float startX, startY;
            private boolean moved = false;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initialX = lp.x;
                        initialY = lp.y;
                        startX = event.getRawX();
                        startY = event.getRawY();
                        moved = false;
                        return true;

                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - startX;
                        float dy = event.getRawY() - startY;
                        if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                            moved = true;
                            lp.x = initialX + (int) dx;
                            lp.y = initialY + (int) dy;
                            wm.updateViewLayout(floatView, lp);
                        }
                        return true;

                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            // Valid clean tap registered!
                            VoskActivity.triggerGlobalToggle(FloatingMicService.this);
                        }
                        return true;
                }
                return false;
            }
        });

        wm.addView(floatView, lp);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        VoskActivity.setEngineListener(null);
        if (floatView != null && wm != null) wm.removeView(floatView);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
