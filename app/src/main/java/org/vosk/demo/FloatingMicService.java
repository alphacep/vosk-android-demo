package org.vosk.demo;

import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.*;
import android.view.*;
import android.view.animation.LinearInterpolator;
import android.widget.*;
import androidx.core.app.NotificationCompat;

public class FloatingMicService extends Service {
    private WindowManager wm;
    private View floatView;
    private TextView micBtn, badge;
    private int touchSlop;
    private ValueAnimator borderAnim;

    @Override
    public void onCreate() {
        super.onCreate();
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        String chId = "vv_floating_ch";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(chId, "Xtalk Floating Mic", NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        Notification n = new NotificationCompat.Builder(this, chId)
            .setContentTitle("Xtalk Floating Mic")
            .setContentText("Tap AMOLED pill to dictate")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build();
        startForeground(101, n);

        initPill();
        VoskActivity.setEngineListener(new VoskActivity.EngineListener() {
            @Override public void onStateChanged(boolean listening) {
                new Handler(Looper.getMainLooper()).post(() -> {
                    stylePill(listening);
                    if (!listening && badge != null) badge.setVisibility(View.GONE);
                });
            }
            @Override public void onPartialText(String live) {
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (badge != null && VoskActivity.isRecording()) {
                        badge.setVisibility(View.VISIBLE);
                        badge.setText(live.length() > 24 ? "..." + live.substring(live.length() - 24) : live);
                    }
                });
            }
        });
    }

    private void stylePill(boolean listening) {
        if (micBtn == null) return;
        micBtn.setTextColor(Color.parseColor(listening ? "#FF003C" : "#00F0FF"));
        micBtn.setText(listening ? " ● REC " : " MIC ");
    }

    private void initPill() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START; lp.x = 20; lp.y = 250;

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);

        micBtn = new TextView(this);
        micBtn.setTextSize(14);
        micBtn.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        micBtn.setPadding(26, 16, 26, 16);

        final int[] colors = {
            Color.parseColor("#00F0FF"), Color.parseColor("#FF003C"),
            Color.parseColor("#FFE600"), Color.parseColor("#FF6B00"),
            Color.parseColor("#00FF66"), Color.parseColor("#00F0FF")
        };
        final float[] angle = {0f};
        Drawable neonBg = new Drawable() {
            final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            final Matrix m = new Matrix();
            @Override public void draw(Canvas c) {
                Rect b = getBounds();
                RectF rf = new RectF(b.left + 3, b.top + 3, b.right - 3, b.bottom - 3);
                fill.setColor(Color.BLACK);
                c.drawRoundRect(rf, 40f, 40f, fill);
                SweepGradient sg = new SweepGradient(rf.centerX(), rf.centerY(), colors, null);
                m.setRotate(angle[0], rf.centerX(), rf.centerY());
                sg.setLocalMatrix(m);
                stroke.setShader(sg);
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(5f);
                c.drawRoundRect(rf, 40f, 40f, stroke);
            }
            @Override public void setAlpha(int a) {}
            @Override public void setColorFilter(ColorFilter cf) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
        micBtn.setBackground(neonBg);
        borderAnim = ValueAnimator.ofFloat(0f, 360f);
        borderAnim.setDuration(2200);
        borderAnim.setRepeatCount(ValueAnimator.INFINITE);
        borderAnim.setInterpolator(new LinearInterpolator());
        borderAnim.addUpdateListener(a -> { angle[0] = (float) a.getAnimatedValue(); micBtn.invalidate(); });
        borderAnim.start();

        stylePill(VoskActivity.isRecording());

        badge = new TextView(this);
        badge.setTextSize(11); badge.setTextColor(Color.parseColor("#00F0FF"));
        badge.setBackgroundColor(Color.BLACK);
        badge.setPadding(12, 10, 12, 10); badge.setVisibility(View.GONE);

        layout.addView(micBtn); layout.addView(badge);
        floatView = layout;

        floatView.setOnTouchListener(new View.OnTouchListener() {
            private int ix, iy; private float sx, sy; private boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    ix = lp.x; iy = lp.y; sx = e.getRawX(); sy = e.getRawY(); moved = false; return true;
                }
                if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    float dx = e.getRawX() - sx, dy = e.getRawY() - sy;
                    if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                        moved = true; lp.x = ix + (int) dx; lp.y = iy + (int) dy;
                        wm.updateViewLayout(floatView, lp);
                    }
                    return true;
                }
                if (e.getAction() == MotionEvent.ACTION_UP) {
                    if (!moved) VoskActivity.triggerGlobalToggle(FloatingMicService.this);
                    return true;
                }
                return false;
            }
        });
        wm.addView(floatView, lp);
    }

    @Override public void onDestroy() {
        super.onDestroy();
        if (borderAnim != null) borderAnim.cancel();
        VoskActivity.setEngineListener(null);
        if (floatView != null && wm != null) wm.removeView(floatView);
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
