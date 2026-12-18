package org.vosk.demo;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import ai.moonshine.voice.MicTranscriber;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class VoskActivity extends Activity {

    private static final int PERM_REQ = 1;
    private MicTranscriber mic;
    private TextView resultView;
    private Button micButton, saveClearBtn, historyBtn;
    private volatile boolean isListening = false;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final StringBuilder committedText = new StringBuilder();
    private File draftFile, logsFile;
    private JSONArray logsArray = new JSONArray();

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);

        draftFile = new File(getFilesDir(), "voicevault_draft.txt");
        logsFile = new File(getFilesDir(), "voicevault_logs.json");
        loadDraft();
        loadLogs();

        resultView = findViewById(R.id.result_text);
        micButton = findViewById(R.id.recognize_mic);
        saveClearBtn = findViewById(R.id.recognize_file);
        historyBtn = findViewById(R.id.pause);

        micButton.setText("Initializing Moonshine...");
        micButton.setEnabled(false);

        if (saveClearBtn != null) {
            saveClearBtn.setEnabled(true);
            saveClearBtn.setText("Save & Clear");
            saveClearBtn.setOnClickListener(v -> saveAndClear());
        }
        if (historyBtn != null) {
            historyBtn.setEnabled(true);
            updateHistoryBtn();
            historyBtn.setOnClickListener(v -> showHistoryDialog());
        }

        resultView.setOnClickListener(v -> copyText(committedText.toString().trim(), "Copied draft!"));
        updateDisplay();

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, PERM_REQ);
        } else {
            setupMoonshine();
        }

        micButton.setOnClickListener(v -> toggleListening());
    }

    private void setupMoonshine() {
        mic = new MicTranscriber(this)
            .onText(text -> runOnUiThread(() -> {
                String live = cleanText(text);
                String base = committedText.toString();
                resultView.setText(base.isEmpty() ? "[" + live + "...]" : base + "\n[" + live + "...]");
            }))
            .onLine(line -> runOnUiThread(() -> {
                String clean = cleanText(line.text);
                if (!clean.isEmpty()) {
                    if (committedText.length() > 0) committedText.append(" ");
                    committedText.append(clean);
                    saveDraft();
                }
                updateDisplay();
            }));

        worker.execute(() -> {
            try {
                mic.load();
                runOnUiThread(() -> {
                    micButton.setText("Start Speaking");
                    micButton.setEnabled(true);
                });
            } catch (Exception e) {
                runOnUiThread(() -> resultView.setText("Load Error: " + e.getMessage()));
            }
        });
    }

    private void toggleListening() {
        if (isListening) {
            try {
                mic.stop();
                isListening = false;
                micButton.setText("Start Speaking");
                updateDisplay();
            } catch (Exception ignored) {}
        } else {
            worker.execute(() -> {
                try {
                    mic.start();
                    isListening = true;
                    runOnUiThread(() -> micButton.setText("Stop Speaking"));
                } catch (Exception e) {
                    runOnUiThread(() -> resultView.setText("Mic Error: " + e.getMessage()));
                }
            });
        }
    }

    private void saveAndClear() {
        String text = committedText.toString().trim();
        if (text.isEmpty()) {
            Toast.makeText(this, "Nothing to save yet.", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            JSONObject entry = new JSONObject();
            entry.put("ts", System.currentTimeMillis());
            entry.put("text", text);
            JSONArray next = new JSONArray();
            next.put(entry);
            for (int i = 0; i < logsArray.length(); i++) next.put(logsArray.getJSONObject(i));
            logsArray = next;
            saveLogs();
            copyText(text, "Saved to History & Copied!");
            committedText.setLength(0);
            saveDraft();
            updateHistoryBtn();
            updateDisplay();
        } catch (Exception e) {
            Toast.makeText(this, "Save error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void showHistoryDialog() {
        if (logsArray.length() == 0) {
            Toast.makeText(this, "No saved logs yet.", Toast.LENGTH_SHORT).show();
            return;
        }
        SimpleDateFormat sdf = new SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault());
        String[] items = new String[logsArray.length()];
        for (int i = 0; i < logsArray.length(); i++) {
            JSONObject obj = logsArray.optJSONObject(i);
            String t = obj != null ? sdf.format(new Date(obj.optLong("ts"))) : "";
            String txt = obj != null ? obj.optString("text", "") : "";
            if (txt.length() > 80) txt = txt.substring(0, 80) + "...";
            items[i] = "[" + t + "] " + txt;
        }
        new AlertDialog.Builder(this)
            .setTitle("VoiceVault History (" + logsArray.length() + ")")
            .setItems(items, (d, idx) -> showLogActions(idx))
            .setNegativeButton("Wipe All", (d, w) -> {
                logsArray = new JSONArray();
                saveLogs();
                updateHistoryBtn();
                Toast.makeText(this, "All logs wiped.", Toast.LENGTH_SHORT).show();
            })
            .setPositiveButton("Close", null)
            .show();
    }

    private void showLogActions(int idx) {
        JSONObject obj = logsArray.optJSONObject(idx);
        if (obj == null) return;
        String full = obj.optString("text", "");
        new AlertDialog.Builder(this)
            .setMessage(full)
            .setPositiveButton("Copy", (d, w) -> copyText(full, "Copied log!"))
            .setNegativeButton("Delete", (d, w) -> {
                JSONArray next = new JSONArray();
                for (int i = 0; i < logsArray.length(); i++) {
                    if (i != idx) next.put(logsArray.optJSONObject(i));
                }
                logsArray = next;
                saveLogs();
                updateHistoryBtn();
                Toast.makeText(this, "Log deleted.", Toast.LENGTH_SHORT).show();
            })
            .setNeutralButton("Back", (d, w) -> showHistoryDialog())
            .show();
    }

    private void updateHistoryBtn() {
        if (historyBtn != null) historyBtn.setText("History (" + logsArray.length() + ")");
    }

    private void updateDisplay() {
        if (committedText.length() > 0) {
            resultView.setText(committedText.toString());
        } else {
            resultView.setText("Tap 'Start Speaking' when ready.\n(Auto-saves locally. Tap text to COPY.)");
        }
    }

    private String cleanText(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = s.replaceAll("(?i)\\bsinnis\\b", "SELinux");
        s = s.replaceAll("(?i)\\byou dead\\b", "uDED");
        s = s.replaceAll("(?i)\\bturmux\\b", "Termux");
        s = s.replaceAll("(?i)\\brupee sign\\b", "₹");
        s = s.replaceAll("(?i)\\barrow right\\b", "->");
        s = s.replaceAll("(?i)\\b(uh+|um+|erm+)\\b", "");
        s = s.replaceAll("\\s+", " ").trim();
        if (s.length() > 0) s = Character.toUpperCase(s.charAt(0)) + s.substring(1);
        return s;
    }

    private void copyText(String text, String toastMsg) {
        if (text.isEmpty()) return;
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("VoiceVault", text));
        Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show();
    }

    private void saveDraft() {
        try (FileOutputStream fos = new FileOutputStream(draftFile)) {
            fos.write(committedText.toString().getBytes());
        } catch (IOException ignored) {}
    }

    private void loadDraft() {
        if (!draftFile.exists()) return;
        try (FileInputStream fis = new FileInputStream(draftFile)) {
            byte[] data = new byte[(int) draftFile.length()];
            fis.read(data);
            committedText.setLength(0);
            committedText.append(new String(data));
        } catch (IOException ignored) {}
    }

    private void saveLogs() {
        try (FileOutputStream fos = new FileOutputStream(logsFile)) {
            fos.write(logsArray.toString().getBytes());
        } catch (IOException ignored) {}
    }

    private void loadLogs() {
        if (!logsFile.exists()) return;
        try (FileInputStream fis = new FileInputStream(logsFile)) {
            byte[] data = new byte[(int) logsFile.length()];
            fis.read(data);
            logsArray = new JSONArray(new String(data));
        } catch (Exception ignored) {
            logsArray = new JSONArray();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        try { if (mic != null) mic.stop(); } catch (Exception ignored) {}
        worker.shutdown();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERM_REQ && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            setupMoonshine();
        } else {
            finish();
        }
    }
                 }
