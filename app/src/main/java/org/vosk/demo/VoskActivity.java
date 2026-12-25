package org.vosk.demo;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.view.animation.AlphaAnimation;
import android.view.animation.LinearInterpolator;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import ai.moonshine.voice.MicTranscriber;
import org.json.*;
import org.vosk.*;
import org.vosk.android.*;
import java.io.*;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;

public class VoskActivity extends Activity {
    private static final int PERM_REQ = 1, OVERLAY_REQ = 2, EXPORT_REQ = 3;

    public interface EngineListener { void onStateChanged(boolean isListening); void onPartialText(String liveText); }
    private static VoskActivity instance;
    private static EngineListener engineListener;
    public static boolean isRecording() { return instance != null && instance.isListening; }
    public static void setEngineListener(EngineListener l) {
        engineListener = l;
        if (engineListener != null && instance != null) engineListener.onStateChanged(instance.isListening);
    }
    public static void triggerGlobalToggle(Context ctx) {
        if (instance != null) instance.runOnUiThread(() -> instance.toggleListening());
        else Toast.makeText(ctx, "Open Xtalk first", Toast.LENGTH_SHORT).show();
    }

    private static final String[] LANG_NAMES = {
        "⚡ Ultimate Power-Creep (Parakeet FP32 • ~2.4 GB / 5GB RAM)",
        "👑 Legendary Tier (Parakeet INT8 • ~661 MB / 2GB RAM)",
        "English (Moonshine • High Accuracy ~245 MB)",
        "Hindi / हिन्दी (Vosk • ~42 MB)", "Spanish / Español (Vosk • ~39 MB)",
        "French / Français (Vosk • ~41 MB)", "German / Deutsch (Vosk • ~45 MB)", "Japanese / 日本語 (Vosk • ~48 MB)"
    };
    private static final String[] LANG_CODES = {"ultimate", "legendary", "en", "hi", "es", "fr", "de", "ja"};
    private static final String[] VOSK_URLS = {
        "", "", "", "https://alphacephei.com/vosk/models/vosk-model-small-hi-0.22.zip",
        "https://alphacephei.com/vosk/models/vosk-model-small-es-0.42.zip",
        "https://alphacephei.com/vosk/models/vosk-model-small-fr-0.22.zip",
        "https://alphacephei.com/vosk/models/vosk-model-small-de-0.15.zip",
        "https://alphacephei.com/vosk/models/vosk-model-small-ja-0.22.zip"
    };

    private MicTranscriber moonshineMic;
    private Model voskModel;
    private SpeechService voskService;
    private Object studioEngineObj; // Lazy loaded to prevent JNI crash on boot
    private TextView resultView;
    private Button micButton, saveClearBtn, historyBtn, langBtn, macroBtn, shareBtn, floatBtn;
    private ProgressBar loaderBar;
    private volatile boolean isListening = false;
    private String activeLang = "";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final StringBuilder committedText = new StringBuilder();
    private File draftFile, logsFile, macrosFile, voskRootDir;
    private SharedPreferences prefs;
    private JSONArray logsArray = new JSONArray();
    private JSONObject macrosObj = new JSONObject();
    private DictionaryEngine dictEngine;
    private ValueAnimator neonAnim;
    private final float[] neonAngle = {0f};
    private final List<View> neonViews = new ArrayList<>();

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        instance = this;
        setContentView(R.layout.main);
        prefs = getSharedPreferences("vv_prefs", MODE_PRIVATE);
        draftFile = new File(getFilesDir(), "voicevault_draft.txt");
        logsFile = new File(getFilesDir(), "voicevault_logs.json");
        macrosFile = new File(getFilesDir(), "voicevault_macros.json");
        voskRootDir = new File(getFilesDir(), "vosk_models");
        committedText.append(readFile(draftFile));
        try { logsArray = new JSONArray(readFile(logsFile)); } catch (Exception e) { logsArray = new JSONArray(); }
        loadMacros();

        dictEngine = new DictionaryEngine(this);
        dictEngine.initAsync(null);

        resultView = findViewById(R.id.result_text);
        resultView.setTextIsSelectable(true);
        micButton = findViewById(R.id.recognize_mic);
        saveClearBtn = findViewById(R.id.recognize_file);
        historyBtn = findViewById(R.id.pause);

        langBtn = new Button(this); langBtn.setText("Lang"); langBtn.setOnClickListener(v -> showLanguageMenu(false));
        macroBtn = new Button(this); macroBtn.setText("Macros"); macroBtn.setOnClickListener(v -> showMacrosDialog());
        shareBtn = new Button(this); shareBtn.setText("Share"); shareBtn.setOnClickListener(v -> shareText(committedText.toString().trim()));
        floatBtn = new Button(this); floatBtn.setText("Float"); floatBtn.setOnClickListener(v -> toggleFloatingMic());
        loaderBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loaderBar.setIndeterminate(true); loaderBar.setVisibility(View.GONE);

        ViewGroup root = null;
        if (micButton.getParent() instanceof ViewGroup) {
            root = (ViewGroup) micButton.getParent();
            root.setPadding(16, 16, 16, 16);
            LinearLayout topRow = new LinearLayout(this);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(4, 4, 4, 4);
            topRow.addView(langBtn, lp); topRow.addView(macroBtn, lp); topRow.addView(shareBtn, lp); topRow.addView(floatBtn, lp);
            root.addView(topRow, 0);
            root.addView(loaderBar, 1);
        }

        applyAmoledTheme(root);
        showSplashOverlay();

        micButton.setText("Select a language first..."); micButton.setEnabled(false);
        if (saveClearBtn != null) { saveClearBtn.setEnabled(true); saveClearBtn.setText("Save & Clear"); saveClearBtn.setOnClickListener(v -> saveAndClear()); }
        if (historyBtn != null) { historyBtn.setEnabled(true); updateHistoryBtn(); historyBtn.setOnClickListener(v -> showHistoryDialog()); }
        resultView.setOnClickListener(v -> copyText(committedText.toString().trim(), "Copied draft!"));
        updateDisplay();
        micButton.setOnClickListener(v -> toggleListening());

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, PERM_REQ);
        } else bootOrPickLanguage();
    }

    private void showSplashOverlay() {
        final TextView splash = new TextView(this);
        splash.setText("X T A L K");
        splash.setTextSize(34);
        splash.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        splash.setTextColor(Color.parseColor("#00F0FF"));
        splash.setBackgroundColor(Color.BLACK);
        splash.setGravity(Gravity.CENTER);
        addContentView(splash, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        AlphaAnimation fade = new AlphaAnimation(1f, 0f);
        fade.setStartOffset(750); fade.setDuration(450);
        fade.setAnimationListener(new android.view.animation.Animation.AnimationListener() {
            @Override public void onAnimationStart(android.view.animation.Animation a) {}
            @Override public void onAnimationRepeat(android.view.animation.Animation a) {}
            @Override public void onAnimationEnd(android.view.animation.Animation a) {
                if (splash.getParent() instanceof ViewGroup) ((ViewGroup) splash.getParent()).removeView(splash);
            }
        });
        splash.startAnimation(fade);
    }

    private void applyAmoledTheme(ViewGroup root) {
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        resultView.setBackgroundColor(Color.BLACK);
        resultView.setTextColor(Color.parseColor("#E2E8F0"));

        if (root != null) styleNeon(root, null, 0f, 6f, 28f);
        styleNeon(langBtn, "#00F0FF", 0f, 4f, 20f);
        styleNeon(macroBtn, "#FFE600", 60f, 4f, 20f);
        styleNeon(shareBtn, "#00FF66", 120f, 4f, 20f);
        styleNeon(floatBtn, "#FF6B00", 180f, 4f, 20f);
        styleNeon(micButton, "#00F0FF", 240f, 4f, 20f);
        if (saveClearBtn != null) styleNeon(saveClearBtn, "#00FF66", 90f, 4f, 20f);
        if (historyBtn != null) styleNeon(historyBtn, "#FFE600", 270f, 4f, 20f);

        neonAnim = ValueAnimator.ofFloat(0f, 360f);
        neonAnim.setDuration(2600);
        neonAnim.setRepeatCount(ValueAnimator.INFINITE);
        neonAnim.setInterpolator(new LinearInterpolator());
        neonAnim.addUpdateListener(a -> {
            neonAngle[0] = (float) a.getAnimatedValue();
            for (View v : neonViews) v.invalidate();
        });
        neonAnim.start();
    }

    private void styleNeon(View v, String textHex, final float offset, final float strokeW, final float radius) {
        final int[] colors = {
            Color.parseColor("#00F0FF"), Color.parseColor("#FF003C"),
            Color.parseColor("#FFE600"), Color.parseColor("#FF6B00"),
            Color.parseColor("#00FF66"), Color.parseColor("#00F0FF")
        };
        Drawable d = new Drawable() {
            final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            final Matrix m = new Matrix();
            @Override public void draw(Canvas c) {
                Rect r = getBounds();
                RectF rf = new RectF(r.left + strokeW, r.top + strokeW, r.right - strokeW, r.bottom - strokeW);
                fill.setColor(Color.BLACK);
                c.drawRoundRect(rf, radius, radius, fill);
                SweepGradient sg = new SweepGradient(rf.centerX(), rf.centerY(), colors, null);
                m.setRotate((neonAngle[0] + offset) % 360f, rf.centerX(), rf.centerY());
                sg.setLocalMatrix(m);
                stroke.setShader(sg);
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(strokeW);
                c.drawRoundRect(rf, radius, radius, stroke);
            }
            @Override public void setAlpha(int a) {}
            @Override public void setColorFilter(ColorFilter cf) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
        v.setBackground(d);
        if (v instanceof Button && textHex != null) ((Button) v).setTextColor(Color.parseColor(textHex));
        if (!neonViews.contains(v)) neonViews.add(v);
    }

    private AlertDialog.Builder darkBuilder() {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
    }

    private AlertDialog showNeon(AlertDialog d, String borderHex) {
        d.show();
        if (d.getWindow() != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.BLACK); bg.setCornerRadius(24f);
            bg.setStroke(3, Color.parseColor(borderHex));
            d.getWindow().setBackgroundDrawable(bg);
        }
        return d;
    }

    private void setLoadingAnim(boolean show) {
        runOnUiThread(() -> {
            if (loaderBar == null) return;
            AlphaAnimation anim = new AlphaAnimation(show ? 0f : 1f, show ? 1f : 0f);
            anim.setDuration(250); loaderBar.startAnimation(anim);
            loaderBar.setVisibility(show ? View.VISIBLE : View.GONE);
        });
    }

    private void toggleFloatingMic() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Enable 'Display over other apps' for Xtalk", Toast.LENGTH_LONG).show();
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())), OVERLAY_REQ);
        } else {
            Intent s = new Intent(this, FloatingMicService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(s); else startService(s);
            Toast.makeText(this, "Floating Mic Active!", Toast.LENGTH_SHORT).show();
        }
    }

    private void loadMacros() {
        try { macrosObj = new JSONObject(readFile(macrosFile)); } catch (Exception e) { macrosObj = new JSONObject(); }
        if (macrosObj.length() == 0) {
            try {
                macrosObj.put("sinnis", "SELinux"); macrosObj.put("you dead", "uDED");
                macrosObj.put("turmux", "Termux"); macrosObj.put("rupee sign", "₹"); macrosObj.put("arrow right", "->");
                writeFile(macrosFile, macrosObj.toString());
            } catch (Exception ignored) {}
        }
    }

    private void showMacrosDialog() {
        List<String> keys = new ArrayList<>();
        Iterator<String> it = macrosObj.keys(); while (it.hasNext()) keys.add(it.next());
        String[] items = new String[keys.size()];
        for (int i = 0; i < keys.size(); i++) items[i] = keys.get(i) + "  ->  " + macrosObj.optString(keys.get(i));
        showNeon(darkBuilder().setTitle("Custom Macros (" + keys.size() + ")")
            .setItems(items, (d, idx) -> {
                String k = keys.get(idx);
                showNeon(darkBuilder().setMessage("Delete macro '" + k + "'?")
                    .setPositiveButton("Delete", (d2, w) -> { macrosObj.remove(k); writeFile(macrosFile, macrosObj.toString()); showMacrosDialog(); })
                    .setNegativeButton("Cancel", null).create(), "#FF003C");
            }).setPositiveButton("+ Add Macro", (d, w) -> showAddMacroDialog()).setNegativeButton("Close", null).create(), "#FFE600");
    }

    private void showAddMacroDialog() {
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL); box.setPadding(40, 20, 40, 10);
        EditText inFrom = new EditText(this); inFrom.setHint("Spoken phrase"); inFrom.setTextColor(Color.WHITE);
        EditText inTo = new EditText(this); inTo.setHint("Replace with"); inTo.setTextColor(Color.WHITE);
        box.addView(inFrom); box.addView(inTo);
        showNeon(darkBuilder().setTitle("New Voice Macro").setView(box)
            .setPositiveButton("Save", (d, w) -> {
                String f = inFrom.getText().toString().trim().toLowerCase(), t = inTo.getText().toString();
                if (!f.isEmpty() && !t.isEmpty()) { try { macrosObj.put(f, t); writeFile(macrosFile, macrosObj.toString()); } catch (Exception ignored) {} }
            }).setNegativeButton("Cancel", null).create(), "#00FF66");
    }

    private void bootOrPickLanguage() {
        String saved = prefs.getString("selected_lang", "");
        if (saved.isEmpty()) showLanguageMenu(true); else initLanguage(saved);
    }

    private void showLanguageMenu(boolean firstLaunch) {
        String[] opts = new String[LANG_NAMES.length + 1];
        System.arraycopy(LANG_NAMES, 0, opts, 0, LANG_NAMES.length);
        opts[LANG_NAMES.length] = "Manage / Delete Downloaded Languages";
        AlertDialog.Builder b = darkBuilder()
            .setTitle(firstLaunch ? "Xtalk — Select Engine" : "Switch Engine / Models")
            .setItems(opts, (d, idx) -> {
                if (idx == LANG_NAMES.length) { showDeleteModelsDialog(); return; }
                String code = LANG_CODES[idx];
                if (code.equals("ultimate") || code.equals("legendary")) { checkParakeetGate(code); return; }
                if (code.equals("en")) { prefs.edit().putString("selected_lang", "en").apply(); initLanguage("en"); }
                else showAccuracyWarning(idx);
            });
        if (!firstLaunch) b.setNegativeButton("Cancel", null); else b.setCancelable(false);
        showNeon(b.create(), "#00F0FF");
    }

    private void checkParakeetGate(String tier) {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        double ramGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0);
        boolean dev = prefs.getBoolean("dev_override", false);
        boolean isUlt = tier.equals("ultimate");
        double reqRam = isUlt ? 15.0 : 9.5;

        if (ramGb >= reqRam || dev) {
            Toast.makeText(this, dev ? "👑 Creator Mode — Loading " + tier.toUpperCase() : "RAM Verified (" + String.format(Locale.US, "%.1f GB", ramGb) + ")", Toast.LENGTH_LONG).show();
            prefs.edit().putString("selected_lang", tier).apply(); initLanguage(tier);
            return;
        }

        String title = isUlt ? "⚡ EXTREME HARDWARE REQUIRED" : "👑 Legendary Hardware Check";
        String body = isUlt
            ? String.format(Locale.US, "WARNING: Ultimate Power-Creep (Parakeet FP32, ~2.4 GB download / 4-5 GB RAM) requires a 16-24 GB RAM beast (RedMagic Golden Saga / Gaming PC / $3,300 flagship).\n\nDetected: %.1f GB RAM.\nRunning this on a normal phone WILL overheat or crash.", ramGb)
            : String.format(Locale.US, "Legendary Tier (Parakeet INT8, ~661 MB download / 1.5-2 GB RAM) requires 10-12 GB+ RAM (Samsung S26 Ultra / Mid-Range PC).\n\nDetected: %.1f GB RAM.\nIt may lag or close background apps on 4-6 GB phones.", ramGb);

        TextView msg = new TextView(this);
        msg.setText(body);
        msg.setTextColor(Color.WHITE);
        msg.setPadding(55, 30, 55, 10);
        msg.setTextSize(14);
        final int[] taps = {0};

        AlertDialog d = darkBuilder().setTitle(title)
            .setView(msg)
            .setPositiveButton("Use Moonshine (EN)", (dlg, w) -> { prefs.edit().putString("selected_lang", "en").apply(); initLanguage("en"); })
            .create();
        msg.setOnClickListener(v -> {
            taps[0]++;
            if (taps[0] >= 5) { d.dismiss(); showDevCodePrompt(tier); }
        });
        showNeon(d, isUlt ? "#FF003C" : "#FFE600");
    }

    private void showDevCodePrompt(String tier) {
        EditText in = new EditText(this);
        in.setHint("Enter Creator Code"); in.setTextColor(Color.WHITE);
        showNeon(darkBuilder().setTitle("🔐 Developer Override").setView(in)
            .setPositiveButton("Unlock", (d, w) -> {
                if (in.getText().toString().trim().equals("XTALK-888")) {
                    prefs.edit().putBoolean("dev_override", true).putString("selected_lang", tier).apply();
                    Toast.makeText(this, "Hello Creator! Developer Mode Unlocked 👑", Toast.LENGTH_LONG).show();
                    initLanguage(tier);
                } else Toast.makeText(this, "Invalid Code", Toast.LENGTH_SHORT).show();
            }).setNegativeButton("Cancel", null).create(), "#FFE600");
    }

    private void showAccuracyWarning(int idx) {
        String code = LANG_CODES[idx];
        showNeon(darkBuilder().setTitle("Accuracy Warning")
            .setMessage("Warning: Choosing " + LANG_NAMES[idx] + " switches to lightweight Vosk, which has much lower accuracy than Moonshine English.\n\nInstall " + code.toUpperCase() + "?")
            .setPositiveButton("Install & Switch", (d, w) -> { prefs.edit().putString("selected_lang", code).apply(); initLanguage(code); })
            .setNegativeButton("Back", (d, w) -> showLanguageMenu(activeLang.isEmpty())).create(), "#FF6B00");
    }

    private void showDeleteModelsDialog() {
        showNeon(darkBuilder().setTitle("Unload & Delete Models")
            .setItems(new String[]{"Delete English (Moonshine ~245 MB)", "Delete Other Languages (Vosk)", "Delete Parakeet Tiers (INT8 + FP32)"}, (d, which) -> {
                setLoadingAnim(true); stopEngines();
                new Thread(() -> {
                    if (which == 0) {
                        deleteDirContents(getCacheDir());
                        File[] files = getFilesDir().listFiles();
                        if (files != null) for (File f : files) {
                            String n = f.getName();
                            if (!n.startsWith("voicevault_") && !n.equals("vosk_models") && !n.equals("words_alpha.txt") && !n.startsWith("nvidia_parakeet_")) deleteRecursive(f);
                        }
                    } else if (which == 1) {
                        deleteRecursive(voskRootDir);
                    } else {
                        try {
                            if (studioEngineObj != null) {
                                ((StudioEngine) studioEngineObj).deleteAllModels();
                            } else {
                                deleteRecursive(new File(getFilesDir(), "nvidia_parakeet_int8"));
                                deleteRecursive(new File(getFilesDir(), "nvidia_parakeet_fp32"));
                            }
                        } catch (Throwable ignored) {}
                    }
                    runOnUiThread(() -> {
                        setLoadingAnim(false);
                        Toast.makeText(this, "Deleted model!", Toast.LENGTH_SHORT).show();
                        if ((activeLang.equals("en") && which == 0) || ((activeLang.equals("legendary") || activeLang.equals("ultimate")) && which == 2) || (!activeLang.equals("en") && !activeLang.equals("legendary") && !activeLang.equals("ultimate") && which == 1)) {
                            prefs.edit().remove("selected_lang").apply(); activeLang = "";
                            langBtn.setText("Lang"); micButton.setEnabled(false); micButton.setText("Select language...");
                        }
                    });
                }).start();
            }).setNegativeButton("Close", null).create(), "#FF003C");
    }

    private void stopEngines() {
        isListening = false;
        if (engineListener != null) engineListener.onStateChanged(false);
        micButton.setTextColor(Color.parseColor("#00F0FF"));
        worker.execute(() -> {
            try { if (moonshineMic != null) moonshineMic.stop(); } catch (Exception ignored) {}
            try { if (voskService != null) { voskService.stop(); voskService.shutdown(); voskService = null; } } catch (Exception ignored) {}
        });
    }

    private boolean isParakeet(String code) {
        return code.equals("legendary") || code.equals("ultimate");
    }

    private void initLanguage(String code) {
        if (isParakeet(code)) {
            stopEngines(); activeLang = code;
            String tag = code.equals("ultimate") ? "ULT" : "LEG";
            langBtn.setText(tag);
            micButton.setEnabled(false); micButton.setText("Loading Parakeet " + tag + "...");
            setLoadingAnim(true);
            worker.execute(() -> {
                try {
                    if (studioEngineObj == null) {
                        studioEngineObj = new StudioEngine(VoskActivity.this);
                    }
                    final StudioEngine se = (StudioEngine) studioEngineObj;
                    se.init(code, msg -> runOnUiThread(() -> langBtn.setText(msg)));
                    runOnUiThread(() -> { setLoadingAnim(false); langBtn.setText(tag); micButton.setText("Start Speaking (" + tag + ")"); micButton.setEnabled(true); });
                } catch (Throwable e) {
                    runOnUiThread(() -> { setLoadingAnim(false); langBtn.setText("Retry"); resultView.setText("Parakeet Error: " + e.getMessage()); });
                }
            });
            return;
        }
        if (code.equals("en")) {
            stopEngines(); activeLang = "en"; langBtn.setText("EN");
            micButton.setEnabled(false); micButton.setText("Loading Moonshine...");
            setLoadingAnim(true);
            moonshineMic = new MicTranscriber(this).onText(t -> runOnUiThread(() -> showLivePartial(cleanText(t)))).onLine(l -> runOnUiThread(() -> appendCommitted(l.text)));
            worker.execute(() -> {
                try {
                    moonshineMic.load();
                    runOnUiThread(() -> { setLoadingAnim(false); micButton.setText("Start Speaking (EN)"); micButton.setEnabled(true); });
                } catch (Exception e) { runOnUiThread(() -> { setLoadingAnim(false); resultView.setText("Load Error: " + e.getMessage()); }); }
            });
            return;
        }
        int idx = 3; for (int i = 3; i < LANG_CODES.length; i++) if (LANG_CODES[i].equals(code)) idx = i;
        final String url = VOSK_URLS[idx]; final File langDir = new File(voskRootDir, code);
        setLoadingAnim(true);
        new Thread(() -> {
            try {
                File mp = findVoskModelFolder(langDir);
                if (mp == null) { runOnUiThread(() -> langBtn.setText("DL " + code.toUpperCase())); downloadAndUnzip(url, langDir, code.toUpperCase()); mp = findVoskModelFolder(langDir); }
                if (mp == null) throw new IOException("Model folder missing");
                final Model loaded = new Model(mp.getAbsolutePath());
                runOnUiThread(() -> {
                    setLoadingAnim(false); stopEngines(); voskModel = loaded; activeLang = code; langBtn.setText(code.toUpperCase());
                    micButton.setText("Start Speaking (" + code.toUpperCase() + ")"); micButton.setEnabled(true);
                });
            } catch (Exception e) { runOnUiThread(() -> { setLoadingAnim(false); langBtn.setText("Retry"); Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show(); }); }
        }).start();
    }

    private File findVoskModelFolder(File dir) {
        if (!dir.exists()) return null;
        if (new File(dir, "conf").exists()) return dir;
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.isDirectory() && new File(k, "conf").exists()) return k;
        return null;
    }

    private void downloadAndUnzip(String urlStr, File destDir, String label) throws IOException {
        deleteRecursive(destDir); destDir.mkdirs();
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true); conn.setConnectTimeout(15000); conn.setReadTimeout(20000); conn.connect();
        long total = conn.getContentLengthLong(), readBytes = 0; int lastPct = -1;
        String destCanon = destDir.getCanonicalPath() + File.separator;
        try (InputStream is = conn.getInputStream(); ZipInputStream zis = new ZipInputStream(is)) {
            ZipEntry entry; byte[] buf = new byte[8192];
            while ((entry = zis.getNextEntry()) != null) {
                File out = new File(destDir, entry.getName());
                if (!out.getCanonicalPath().startsWith(destCanon)) throw new SecurityException("Bad zip path");
                if (entry.isDirectory()) out.mkdirs();
                else {
                    if (out.getParentFile() != null) out.getParentFile().mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        int n;
                        while ((n = zis.read(buf)) > 0) {
                            fos.write(buf, 0, n); readBytes += n;
                            int pct = total > 0 ? (int) Math.min(100, (readBytes * 100) / total) : -1;
                            if (pct != lastPct) { lastPct = pct; final String msg = pct >= 0 ? label + " " + pct + "%" : (readBytes / (1024 * 1024)) + "MB"; runOnUiThread(() -> langBtn.setText(msg)); }
                        }
                    }
                }
                zis.closeEntry();
            }
        } finally { conn.disconnect(); }
    }

    public void toggleListening() {
        if (activeLang.isEmpty()) { showLanguageMenu(true); return; }
        if (isListening) {
            if (isParakeet(activeLang) && studioEngineObj != null) {
                try {
                    String res = ((StudioEngine) studioEngineObj).stopAndTranscribe();
                    if (!res.isEmpty()) appendCommitted(res);
                } catch (Throwable ignored) {}
            }
            stopEngines(); micButton.setText("Start Speaking (" + activeLang.toUpperCase() + ")");
            copyText(committedText.toString().trim(), "Copied!"); updateDisplay(); return;
        }
        micButton.setTextColor(Color.parseColor("#FF003C"));
        if (isParakeet(activeLang) && studioEngineObj != null) {
            try {
                ((StudioEngine) studioEngineObj).startRecording();
                isListening = true;
                if (engineListener != null) engineListener.onStateChanged(true);
                micButton.setText("● REC (" + activeLang.toUpperCase() + ") - Tap to Stop");
            } catch (Throwable e) {
                micButton.setTextColor(Color.parseColor("#00F0FF"));
                resultView.setText("Studio Mic Error: " + e.getMessage());
            }
        } else if (activeLang.equals("en")) {
            worker.execute(() -> {
                try {
                    moonshineMic.start(); isListening = true;
                    if (engineListener != null) engineListener.onStateChanged(true);
                    runOnUiThread(() -> micButton.setText("● REC (EN) - Tap to Stop"));
                } catch (Exception e) { runOnUiThread(() -> { micButton.setTextColor(Color.parseColor("#00F0FF")); resultView.setText("Mic Error: " + e.getMessage()); }); }
            });
        } else {
            try {
                voskService = new SpeechService(new Recognizer(voskModel, 16000.0f), 16000.0f);
                voskService.startListening(new RecognitionListener() {
                    @Override public void onPartialResult(String h) { try { String p = new JSONObject(h).optString("partial", "").trim(); if (!p.isEmpty()) runOnUiThread(() -> showLivePartial(cleanText(p))); } catch (Exception ignored) {} }
                    @Override public void onResult(String h) { try { String t = new JSONObject(h).optString("text", "").trim(); if (!t.isEmpty()) runOnUiThread(() -> appendCommitted(t)); } catch (Exception ignored) {} }
                    @Override public void onFinalResult(String h) { onResult(h); }
                    @Override public void onError(Exception e) { runOnUiThread(() -> resultView.setText("Vosk Error: " + e.getMessage())); }
                    @Override public void onTimeout() {}
                });
                isListening = true; if (engineListener != null) engineListener.onStateChanged(true);
                micButton.setText("● REC (" + activeLang.toUpperCase() + ")");
            } catch (Exception e) { micButton.setTextColor(Color.parseColor("#00F0FF")); resultView.setText("Mic Error: " + e.getMessage()); }
        }
    }

    private void showLivePartial(String live) {
        String b = committedText.toString();
        resultView.setText(b.isEmpty() ? "[" + live + "...]" : b + "\n[" + live + "...]");
        if (engineListener != null) engineListener.onPartialText(live);
    }

    private void appendCommitted(String raw) {
        if (raw == null) return;
        String lower = raw.trim().toLowerCase();
        if (lower.matches(".*\\b(backspace|delete word|undo word)\\b.*")) {
            String cur = committedText.toString().trim(); int lastSpace = cur.lastIndexOf(" ");
            committedText.setLength(0); if (lastSpace > 0) committedText.append(cur.substring(0, lastSpace));
            writeFile(draftFile, committedText.toString()); updateDisplay(); Toast.makeText(this, "Backspace", Toast.LENGTH_SHORT).show(); return;
        }
        if (lower.matches(".*\\b(undo last|delete last|erase last)\\b.*")) {
            String cur = committedText.toString().trim(); int cut = Math.max(cur.lastIndexOf(". "), cur.lastIndexOf("\n"));
            committedText.setLength(0); if (cut > 0) committedText.append(cur.substring(0, cut + 1).trim());
            writeFile(draftFile, committedText.toString()); updateDisplay(); Toast.makeText(this, "Sentence deleted!", Toast.LENGTH_SHORT).show(); return;
        }
        String c = cleanText(raw);
        if (!c.isEmpty()) {
            if (!c.endsWith(".") && !c.endsWith("?") && !c.endsWith("!") && !c.endsWith(",") && !c.endsWith("\n")) c = c + ".";
            if (committedText.length() > 0 && !c.startsWith("\n")) committedText.append(" ");
            committedText.append(c); writeFile(draftFile, committedText.toString());
        }
        updateDisplay();
    }

    private String cleanText(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        List<String> keys = new ArrayList<>(); Iterator<String> it = macrosObj.keys(); while (it.hasNext()) keys.add(it.next());
        keys.sort((a, b) -> b.length() - a.length());
        for (String k : keys) s = s.replaceAll("(?i)\\b" + java.util.regex.Pattern.quote(k) + "\\b", java.util.regex.Matcher.quoteReplacement(macrosObj.optString(k)));
        s = s.replaceAll("(?i)\\b(comma|karma|carma|calmer|coma)\\b", ",")
            .replaceAll("(?i)\\b(period|full stop)\\b", ".").replaceAll("(?i)\\b(question mark)\\b", "?")
            .replaceAll("(?i)\\b(exclamation mark)\\b", "!").replaceAll("(?i)\\b(new line)\\b", "\n")
            .replaceAll("(?i)\\b(uh+|um+|erm+)\\b", "").replaceAll(" +([.,?!])", "$1").replaceAll(" +", " ").trim();
        if (dictEngine != null && dictEngine.isLoaded()) s = dictEngine.cleanSentence(s);
        return s.length() > 0 ? Character.toUpperCase(s.charAt(0)) + s.substring(1) : s;
    }

    private void saveToHistory(String text) {
        if (text == null || text.trim().isEmpty()) return;
        try {
            JSONObject entry = new JSONObject().put("ts", System.currentTimeMillis()).put("text", text.trim());
            JSONArray next = new JSONArray().put(entry);
            for (int i = 0; i < logsArray.length(); i++) next.put(logsArray.getJSONObject(i));
            logsArray = next; writeFile(logsFile, logsArray.toString()); updateHistoryBtn();
        } catch (Exception ignored) {}
    }

    private void saveAndClear() {
        String text = committedText.toString().trim();
        if (text.isEmpty()) { Toast.makeText(this, "Nothing to save.", Toast.LENGTH_SHORT).show(); return; }
        saveToHistory(text);
        ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Xtalk", text));
        committedText.setLength(0); writeFile(draftFile, ""); updateDisplay();
        Toast.makeText(this, "Saved & Copied!", Toast.LENGTH_SHORT).show();
    }

    private void showHistoryDialog() {
        if (logsArray.length() == 0) { Toast.makeText(this, "No saved logs yet.", Toast.LENGTH_SHORT).show(); return; }
        SimpleDateFormat sdf = new SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault());
        String[] items = new String[logsArray.length()];
        for (int i = 0; i < logsArray.length(); i++) {
            JSONObject o = logsArray.optJSONObject(i); String txt = o != null ? o.optString("text", "") : "";
            items[i] = "[" + (o != null ? sdf.format(new Date(o.optLong("ts"))) : "") + "] " + (txt.length() > 65 ? txt.substring(0, 65) + "..." : txt);
        }
        showNeon(darkBuilder().setTitle("History (" + logsArray.length() + ")").setItems(items, (d, idx) -> showLogActions(idx))
            .setNeutralButton("Export .txt", (d, w) -> exportLogsTxt())
            .setNegativeButton("Wipe All", (d, w) -> { logsArray = new JSONArray(); writeFile(logsFile, "[]"); updateHistoryBtn(); })
            .setPositiveButton("Close", null).create(), "#00FF66");
    }

    private void exportLogsTxt() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain").putExtra(Intent.EXTRA_TITLE, "Xtalk_Logs.txt");
        startActivityForResult(i, EXPORT_REQ);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == EXPORT_REQ && res == RESULT_OK && data != null && data.getData() != null) {
            try (OutputStream os = getContentResolver().openOutputStream(data.getData())) {
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());
                StringBuilder out = new StringBuilder("=== XTALK LOGS ===\n\n");
                for (int i = 0; i < logsArray.length(); i++) {
                    JSONObject o = logsArray.optJSONObject(i);
                    if (o != null) out.append("[").append(sdf.format(new Date(o.optLong("ts")))).append("]\n").append(o.optString("text")).append("\n\n");
                }
                os.write(out.toString().getBytes());
                Toast.makeText(this, "Exported Xtalk_Logs.txt!", Toast.LENGTH_SHORT).show();
            } catch (Exception e) { Toast.makeText(this, "Export error: " + e.getMessage(), Toast.LENGTH_SHORT).show(); }
        }
    }

    private void showLogActions(int idx) {
        JSONObject o = logsArray.optJSONObject(idx); if (o == null) return;
        String full = o.optString("text", "");
        showNeon(darkBuilder().setMessage(full)
            .setPositiveButton("Copy", (d, w) -> copyText(full, "Copied!"))
            .setNeutralButton("Share", (d, w) -> shareText(full))
            .setNegativeButton("Delete", (d, w) -> {
                JSONArray next = new JSONArray(); for (int i = 0; i < logsArray.length(); i++) if (i != idx) next.put(logsArray.optJSONObject(i));
                logsArray = next; writeFile(logsFile, logsArray.toString()); updateHistoryBtn();
            }).create(), "#00F0FF");
    }

    private void shareText(String text) {
        if (text.isEmpty()) { Toast.makeText(this, "Nothing to share.", Toast.LENGTH_SHORT).show(); return; }
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share via"));
    }

    private void updateHistoryBtn() { if (historyBtn != null) historyBtn.setText("History (" + logsArray.length() + ")"); }
    private void updateDisplay() { resultView.setText(committedText.length() > 0 ? committedText.toString() : "Tap 'Start Speaking'. Say 'period', 'comma', 'backspace', 'undo last'."); }

    private void copyText(String text, String msg) {
        if (text.isEmpty()) return;
        ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Xtalk", text));
        if (XtalkAccessibilityService.autoInsertText(text)) {
            saveToHistory(text); committedText.setLength(0); writeFile(draftFile, ""); updateDisplay();
            Toast.makeText(this, "Inserted & Saved!", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        }
    }

    private String readFile(File f) { if (!f.exists()) return ""; try (FileInputStream fis = new FileInputStream(f)) { byte[] d = new byte[(int) f.length()]; fis.read(d); return new String(d); } catch (IOException e) { return ""; } }
    private void writeFile(File f, String s) { try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(s.getBytes()); } catch (IOException ignored) {} }
    private void deleteRecursive(File f) { if (f == null || !f.exists()) return; if (f.isDirectory()) { File[] k = f.listFiles(); if (k != null) for (File x : k) deleteRecursive(x); } f.delete(); }
    private void deleteDirContents(File d) { if (d != null && d.exists()) { File[] k = d.listFiles(); if (k != null) for (File x : k) deleteRecursive(x); } }

    @Override public void onDestroy() {
        super.onDestroy();
        if (neonAnim != null) neonAnim.cancel();
        instance = null; stopEngines(); worker.shutdown();
    }
    @Override public void onRequestPermissionsResult(int req, @NonNull String[] p, @NonNull int[] g) {
        super.onRequestPermissionsResult(req, p, g);
        if (req == PERM_REQ && g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) bootOrPickLanguage(); else finish();
    }
}
