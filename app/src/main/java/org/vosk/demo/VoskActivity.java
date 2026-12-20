package org.vosk.demo;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import ai.moonshine.voice.MicTranscriber;
import org.json.*;
import java.io.*;
import java.util.concurrent.*;

public class VoskActivity extends Activity {
    private static final int PERM_REQ = 1;

    public interface EngineListener {
        void onStateChanged(boolean isListening);
        void onPartialText(String liveText);
    }

    private static VoskActivity instance;
    private static EngineListener engineListener;

    public static boolean isRecording() {
        return instance != null && instance.isListening;
    }

    public static void setEngineListener(EngineListener l) {
        engineListener = l;
        if (engineListener != null && instance != null) {
            engineListener.onStateChanged(instance.isListening);
        }
    }

    public static void triggerGlobalToggle(Context ctx) {
        if (instance != null) {
            instance.runOnUiThread(() -> instance.toggleListening());
        } else {
            Toast.makeText(ctx, "Open VoiceVault first", Toast.LENGTH_SHORT).show();
        }
    }

    private MicTranscriber moonshineMic;
    private TextView resultView;
    private Button micButton, floatBtn;
    private volatile boolean isListening = false;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final StringBuilder committedText = new StringBuilder();
    private File draftFile;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        instance = this;
        setContentView(R.layout.main);

        draftFile = new File(getFilesDir(), "voicevault_draft.txt");
        committedText.append(readFile(draftFile));

        resultView = findViewById(R.id.result_text);
        micButton = findViewById(R.id.recognize_mic);
        floatBtn = new Button(this);
        floatBtn.setText("Floating 🎙️");
        floatBtn.setOnClickListener(v -> toggleFloatingMic());

        if (micButton.getParent() instanceof ViewGroup) {
            ((ViewGroup) micButton.getParent()).addView(floatBtn, 0);
        }

        micButton.setText("Loading Moonshine...");
        micButton.setEnabled(false);

        // Hide unused legacy buttons
        if (findViewById(R.id.recognize_file) != null) findViewById(R.id.recognize_file).setVisibility(View.GONE);
        if (findViewById(R.id.pause) != null) findViewById(R.id.pause).setVisibility(View.GONE);

        resultView.setOnClickListener(v -> copyText(committedText.toString().trim()));
        updateDisplay();
        micButton.setOnClickListener(v -> toggleListening());

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, PERM_REQ);
        } else {
            initMoonshine();
        }
    }

    private void initMoonshine() {
        moonshineMic = new MicTranscriber(this)
            .onText(t -> runOnUiThread(() -> showLivePartial(cleanText(t))))
            .onLine(l -> runOnUiThread(() -> appendCommitted(l.text)));

        worker.execute(() -> {
            try {
                moonshineMic.load();
                runOnUiThread(() -> {
                    micButton.setText("Start Speaking");
                    micButton.setEnabled(true);
                });
            } catch (Exception e) {
                runOnUiThread(() -> resultView.setText("Load Error: " + e.getMessage()));
            }
        });
    }

    private void toggleFloatingMic() {
        Intent s = new Intent(this, FloatingMicService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(s);
        else startService(s);
        Toast.makeText(this, "Floating Mic Active!", Toast.LENGTH_SHORT).show();
    }

    public void toggleListening() {
        if (isListening) {
            stopListening();
        } else {
            startListening();
        }
    }

    private void startListening() {
        worker.execute(() -> {
            try {
                moonshineMic.start();
                isListening = true;
                if (engineListener != null) engineListener.onStateChanged(true);
                runOnUiThread(() -> micButton.setText("Stop Speaking"));
            } catch (Exception e) {
                runOnUiThread(() -> resultView.setText("Mic Error: " + e.getMessage()));
            }
        });
    }

    private void stopListening() {
        isListening = false;
        if (engineListener != null) engineListener.onStateChanged(false);
        try { if (moonshineMic != null) moonshineMic.stop(); } catch (Exception ignored) {}
        micButton.setText("Start Speaking");
        copyText(committedText.toString().trim());
        updateDisplay();
    }

    private void showLivePartial(String live) {
        String b = committedText.toString();
        resultView.setText(b.isEmpty() ? "[" + live + "...]" : b + "\n[" + live + "...]");
        if (engineListener != null) engineListener.onPartialText(live);
    }

    private void appendCommitted(String raw) {
        if (raw == null) return;
        String c = cleanText(raw);
        if (!c.isEmpty()) {
            if (committedText.length() > 0 && !c.startsWith("\n")) committedText.append(" ");
            committedText.append(c);
            writeFile(draftFile, committedText.toString());
        }
        updateDisplay();
    }

    private String cleanText(String raw) {
        if (raw == null) return "";
        String s = raw.trim()
            .replaceAll("(?i)\\b(comma|karma|carma|calmer|coma)\\b", ",")
            .replaceAll("(?i)\\b(period|full stop)\\b", ".")
            .replaceAll("(?i)\\b(question mark)\\b", "?")
            .replaceAll("(?i)\\b(exclamation mark)\\b", "!")
            .replaceAll("(?i)\\b(new line)\\b", "\n")
            .replaceAll("(?i)\\b(uh+|um+|erm+)\\b", "")
            .replaceAll(" +([.,?!])", "$1").replaceAll(" +", " ").trim();
        return s.length() > 0 ? Character.toUpperCase(s.charAt(0)) + s.substring(1) : s;
    }

    private void updateDisplay() {
        resultView.setText(committedText.length() > 0 ? committedText.toString() : "Tap 'Start Speaking'.");
    }

    private void copyText(String text) {
        if (text.isEmpty()) return;
        ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("VoiceVault", text));
        Toast.makeText(this, "Copied to clipboard!", Toast.LENGTH_SHORT).show();
    }

    private String readFile(File f) {
        if (!f.exists()) return "";
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] d = new byte[(int) f.length()];
            fis.read(d);
            return new String(d);
        } catch (IOException e) { return ""; }
    }

    private void writeFile(File f, String s) {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(s.getBytes());
        } catch (IOException ignored) {}
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        instance = null;
        try { if (moonshineMic != null) moonshineMic.stop(); } catch (Exception ignored) {}
        worker.shutdown();
    }

    @Override
    public void onRequestPermissionsResult(int req, @NonNull String[] p, @NonNull int[] g) {
        super.onRequestPermissionsResult(req, p, g);
        if (req == PERM_REQ && g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) {
            initMoonshine();
        } else {
            finish();
        }
    }
}
