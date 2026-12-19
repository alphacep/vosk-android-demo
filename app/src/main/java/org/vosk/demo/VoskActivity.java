package org.vosk.demo;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import ai.moonshine.voice.MicTranscriber;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.RecognitionListener;
import org.vosk.android.SpeechService;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class VoskActivity extends Activity {

    private static final int PERM_REQ = 1;
    private static final String PREFS = "vv_prefs";
    private static final String KEY_LANG = "selected_lang";

    private static final String[] LANG_NAMES = {
        "English (Moonshine • High Accuracy ~245 MB)",
        "Hindi / हिन्दी (Vosk • ~42 MB)",
        "Spanish / Español (Vosk • ~39 MB)",
        "French / Français (Vosk • ~41 MB)",
        "German / Deutsch (Vosk • ~45 MB)",
        "Japanese / 日本語 (Vosk • ~48 MB)"
    };
    private static final String[] LANG_CODES = {"en", "hi", "es", "fr", "de", "ja"};
    private static final String[] VOSK_URLS = {
        "",
        "https://alphacephei.com/vosk/models/vosk-model-small-hi-0.22.zip",
        "https://alphacephei.com/vosk/models/vosk-model-small-es-0.42.zip",
        "https://alphacephei.com/vosk/models/vosk-model-small-fr-0.22.zip",
        "https://alphacephei.com/vosk/models/vosk-model-small-de-0.15.zip",
        "https://alphacephei.com/vosk/models/vosk-model-small-ja-0.22.zip"
    };

    private MicTranscriber moonshineMic;
    private Model voskModel;
    private SpeechService voskService;
    private TextView resultView;
    private Button micButton, saveClearBtn, historyBtn, langBtn;

    private volatile boolean isListening = false;
    private String activeLang = "";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final StringBuilder committedText = new StringBuilder();
    private File draftFile, logsFile, voskRootDir;
    private SharedPreferences prefs;
    private JSONArray logsArray = new JSONArray();

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        draftFile = new File(getFilesDir(), "voicevault_draft.txt");
        logsFile = new File(getFilesDir(), "voicevault_logs.json");
        voskRootDir = new File(getFilesDir(), "vosk_models");
        loadDraft();
        loadLogs();

        resultView = findViewById(R.id.result_text);
        micButton = findViewById(R.id.recognize_mic);
        saveClearBtn = findViewById(R.id.recognize_file);
        historyBtn = findViewById(R.id.pause);

        // Add Language Button cleanly at the top without editing XML
        langBtn = new Button(this);
        langBtn.setText("Language: Select...");
        langBtn.setOnClickListener(v -> showLanguageMenu(false));
        if (micButton.getParent() instanceof ViewGroup) {
            ((ViewGroup) micButton.getParent()).addView(langBtn, 0);
        }

        micButton.setText("Select a language first...");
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

        micButton.setOnClickListener(v -> toggleListening());

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, PERM_REQ);
        } else {
            bootOrPickLanguage();
        }
    }

    private void bootOrPickLanguage() {
        String saved = prefs.getString(KEY_LANG, "");
        if (saved.isEmpty()) {
            showLanguageMenu(true);
        } else {
            initLanguage(saved);
        }
    }

    private void showLanguageMenu(boolean firstLaunch) {
        String[] options = new String[LANG_NAMES.length + 1];
        System.arraycopy(LANG_NAMES, 0, options, 0, LANG_NAMES.length);
        options[LANG_NAMES.length] = "Manage / Delete Downloaded Languages";

        AlertDialog.Builder b = new AlertDialog.Builder(this)
            .setTitle(firstLaunch ? "Welcome — Select Language & Model" : "Switch Language / Models")
            .setItems(options, (d, idx) -> {
                if (idx == LANG_NAMES.length) {
                    showDeleteModelsDialog();
                    return;
                }
                String code = LANG_CODES[idx];
                if (code.equals("en")) {
                    prefs.edit().putString(KEY_LANG, "en").apply();
                    initLanguage("en");
                } else {
                    showAccuracyWarning(idx);
                }
            });
        if (!firstLaunch) b.setNegativeButton("Cancel", null);
        else b.setCancelable(false);
        b.show();
    }

    private void showAccuracyWarning(int idx) {
        String name = LANG_NAMES[idx];
        String code = LANG_CODES[idx];
        new AlertDialog.Builder(this)
            .setTitle("Accuracy Warning")
            .setMessage("Warning: Choosing " + name + " disables Moonshine and switches to lightweight Vosk, which has much lower accuracy than Moonshine English.\n\nDownload and install " + code.toUpperCase() + " now?")
            .setPositiveButton("Install & Switch", (d, w) -> {
                prefs.edit().putString(KEY_LANG, code).apply();
                initLanguage(code);
            })
            .setNegativeButton("Back", (d, w) -> showLanguageMenu(activeLang.isEmpty()))
            .show();
    }

    private void showDeleteModelsDialog() {
        new AlertDialog.Builder(this)
            .setTitle("Delete Cached Language Models")
            .setItems(new String[]{
                "Delete English (Moonshine ~245 MB cache)",
                "Delete Other Languages (Vosk models)"
            }, (d, which) -> {
                stopEngines();
                if (which == 0) {
                    deleteDirContents(getCacheDir());
                    File[] files = getFilesDir().listFiles();
                    if (files != null) {
                        for (File f : files) {
                            String n = f.getName();
                            if (!n.equals("voicevault_draft.txt") && !n.equals("voicevault_logs.json") && !n.equals("vosk_models")) {
                                deleteRecursive(f);
                            }
                        }
                    }
                    Toast.makeText(this, "Moonshine English cache deleted!", Toast.LENGTH_SHORT).show();
                } else {
                    deleteRecursive(voskRootDir);
                    Toast.makeText(this, "Vosk language models deleted!", Toast.LENGTH_SHORT).show();
                }
                if (activeLang.equals("en") && which == 0 || !activeLang.equals("en") && which == 1) {
                    prefs.edit().remove(KEY_LANG).apply();
                    activeLang = "";
                    langBtn.setText("Language: Select...");
                    micButton.setEnabled(false);
                    micButton.setText("Select a language first...");
                }
            })
            .setNegativeButton("Close", null)
            .show();
    }

    private void stopEngines() {
        isListening = false;
        try { if (moonshineMic != null) moonshineMic.stop(); } catch (Exception ignored) {}
        try { if (voskService != null) { voskService.stop(); voskService.shutdown(); voskService = null; } } catch (Exception ignored) {}
    }

    private void initLanguage(String code) {
        stopEngines();
        activeLang = code;
        langBtn.setText("Language: " + code.toUpperCase() + (code.equals("en") ? " (Moonshine)" : " (Vosk)") + "  [Tap to switch]");
        micButton.setEnabled(false);

        if (code.equals("en")) {
            micButton.setText("Loading Moonshine English...");
            moonshineMic = new MicTranscriber(this)
                .onText(text -> runOnUiThread(() -> showLivePartial(cleanText(text))))
                .onLine(line -> runOnUiThread(() -> appendCommitted(line.text)));

            worker.execute(() -> {
                try {
                    moonshineMic.load();
                    runOnUiThread(() -> {
                        micButton.setText("Start Speaking (EN)");
                        micButton.setEnabled(true);
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> resultView.setText("Moonshine Load Error: " + e.getMessage()));
                }
            });
        } else {
            int idx = 1;
            for (int i = 1; i < LANG_CODES.length; i++) if (LANG_CODES[i].equals(code)) idx = i;
            final String url = VOSK_URLS[idx];
            final File langDir = new File(voskRootDir, code);

            worker.execute(() -> {
                try {
                    File modelPath = findVoskModelFolder(langDir);
                    if (modelPath == null) {
                        runOnUiThread(() -> micButton.setText("Downloading " + code.toUpperCase() + " model..."));
                        downloadAndUnzip(url, langDir, code.toUpperCase());
                        modelPath = findVoskModelFolder(langDir);
                    }
                    if (modelPath == null) throw new IOException("Model folder missing after unzip");
                    runOnUiThread(() -> micButton.setText("Opening " + code.toUpperCase() + " engine..."));
                    voskModel = new Model(modelPath.getAbsolutePath());
                    runOnUiThread(() -> {
                        micButton.setText("Start Speaking (" + code.toUpperCase() + ")");
                        micButton.setEnabled(true);
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        micButton.setText("Retry / Switch Language");
                        resultView.setText("Download/Load Error: " + e.getMessage());
                    });
                }
            });
        }
    }

    private File findVoskModelFolder(File dir) {
        if (!dir.exists()) return null;
        if (new File(dir, "conf").exists()) return dir;
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isDirectory() && new File(k, "conf").exists()) return k;
            }
        }
        return null;
    }

    private void downloadAndUnzip(String urlStr, File destDir, String label) throws IOException {
        deleteRecursive(destDir);
        destDir.mkdirs();
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.connect();
        long total = conn.getContentLengthLong();
        long readBytes = 0;

        try (InputStream is = conn.getInputStream(); ZipInputStream zis = new ZipInputStream(is)) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zis.getNextEntry()) != null) {
                File out = new File(destDir, entry.getName());
                if (!out.getCanonicalPath().startsWith(destDir.getCanonicalPath() + File.separator)) {
                    throw new SecurityException("Bad zip path");
                }
                if (entry.isDirectory()) {
                    out.mkdirs();
                } else {
                    if (out.getParentFile() != null) out.getParentFile().mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        int n;
                        while ((n = zis.read(buf)) > 0) {
                            fos.write(buf, 0, n);
                            readBytes += n;
                            if (total > 0) {
                                final int pct = (int) Math.min(99, (readBytes * 100) / total);
                                runOnUiThread(() -> micButton.setText("Downloading " + label + "... " + pct + "%"));
                            }
                        }
                    }
                }
                zis.closeEntry();
            }
        }
    }

    private void toggleListening() {
        if (activeLang.isEmpty()) { showLanguageMenu(true); return; }
        if (isListening) {
            stopEngines();
            micButton.setText("Start Speaking (" + activeLang.toUpperCase() + ")");
            updateDisplay();
            return;
        }
        if (activeLang.equals("en")) {
            worker.execute(() -> {
                try {
                    moonshineMic.start();
                    isListening = true;
                    runOnUiThread(() -> micButton.setText("Stop Speaking (EN)"));
                } catch (Exception e) {
                    runOnUiThread(() -> resultView.setText("Mic Error: " + e.getMessage()));
                }
            });
        } else {
            try {
                Recognizer rec = new Recognizer(voskModel, 16000.0f);
                voskService = new SpeechService(rec, 16000.0f);
                voskService.startListening(new RecognitionListener() {
                    @Override public void onPartialResult(String h) {
                        try {
                            String p = new JSONObject(h).optString("partial", "").trim();
                            if (!p.isEmpty()) runOnUiThread(() -> showLivePartial(cleanText(p)));
                        } catch (Exception ignored) {}
                    }
                    @Override public void onResult(String h) {
                        try {
                            String t = new JSONObject(h).optString("text", "").trim();
                            if (!t.isEmpty()) runOnUiThread(() -> appendCommitted(t));
                        } catch (Exception ignored) {}
                    }
                    @Override public void onFinalResult(String h) { onResult(h); }
                    @Override public void onError(Exception e) {
                        runOnUiThread(() -> resultView.setText("Vosk Error: " + e.getMessage()));
                    }
                    @Override public void onTimeout() {}
                });
                isListening = true;
                micButton.setText("Stop Speaking (" + activeLang.toUpperCase() + ")");
            } catch (Exception e) {
                resultView.setText("Mic Error: " + e.getMessage());
            }
        }
    }

    private void showLivePartial(String live) {
        String base = committedText.toString();
        resultView.setText(base.isEmpty() ? "[" + live + "...]" : base + "\n[" + live + "...]");
    }

    private void appendCommitted(String raw) {
        String clean = cleanText(raw);
        if (!clean.isEmpty()) {
            if (committedText.length() > 0) committedText.append(" ");
            committedText.append(clean);
            saveDraft();
        }
        updateDisplay();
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
            .setTitle("History (" + logsArray.length() + ")")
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
                for (int i = 0; i < logsArray.length(); i++) if (i != idx) next.put(logsArray.optJSONObject(i));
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
        if (committedText.length() > 0) resultView.setText(committedText.toString());
        else resultView.setText("Tap 'Start Speaking' when ready.\n(Auto-saves locally. Tap text to COPY.)");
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
        } catch (Exception ignored) { logsArray = new JSONArray(); }
    }

    private void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }

    private void deleteDirContents(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
    }

    @Override public void onDestroy() { super.onDestroy(); stopEngines(); worker.shutdown(); }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERM_REQ && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            bootOrPickLanguage();
        } else {
            finish();
        }
    }
}
