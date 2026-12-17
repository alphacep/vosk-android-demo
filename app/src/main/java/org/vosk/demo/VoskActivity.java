package org.vosk.demo;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONException;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.RecognitionListener;
import org.vosk.android.SpeechService;
import org.vosk.android.StorageService;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

public class VoskActivity extends Activity implements RecognitionListener {

    private static final int PERMISSIONS_REQUEST_RECORD_AUDIO = 1;

    private Model model;
    private SpeechService speechService;
    private TextView resultView;
    private Button micButton;

    private final StringBuilder committedText = new StringBuilder();
    private String currentPartial = "";
    private File draftFile;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);

        draftFile = new File(getFilesDir(), "voicevault_draft.txt");
        loadDraft();

        resultView = findViewById(R.id.result_text);
        micButton = findViewById(R.id.recognize_mic);

        View fileBtn = findViewById(R.id.recognize_file);
        if (fileBtn != null) fileBtn.setVisibility(View.GONE);
        View pauseBtn = findViewById(R.id.pause);
        if (pauseBtn != null) pauseBtn.setVisibility(View.GONE);

        resultView.setOnClickListener(v -> copyToClipboard());
        updateDisplay();

        LibVosk.setLogLevel(LogLevel.INFO);
        micButton.setOnClickListener(view -> toggleMic());

        int permissionCheck = ContextCompat.checkSelfPermission(getApplicationContext(), Manifest.permission.RECORD_AUDIO);
        if (permissionCheck != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSIONS_REQUEST_RECORD_AUDIO);
        } else {
            initModel();
        }
    }

    private void initModel() {
        StorageService.unpack(this, "model-en-us", "model",
                (model) -> {
                    this.model = model;
                    micButton.setEnabled(true);
                    micButton.setText("Start Speaking");
                },
                (exception) -> setErrorState("Model error: " + exception.getMessage()));
    }

    private void toggleMic() {
        if (speechService != null) {
            speechService.stop();
            speechService = null;
            currentPartial = "";
            micButton.setText("Start Speaking");
            updateDisplay();
        } else {
            if (model == null) return;
            try {
                Recognizer rec = new Recognizer(model, 16000.0f);
                speechService = new SpeechService(rec, 16000.0f);
                speechService.startListening(this);
                micButton.setText("Stop Speaking (Listening...)");
            } catch (IOException e) {
                setErrorState(e.getMessage());
            }
        }
    }

    @Override
    public void onPartialResult(String hypothesis) {
        try {
            JSONObject json = new JSONObject(hypothesis);
            currentPartial = json.optString("partial", "").trim();
            updateDisplay();
        } catch (JSONException ignored) {}
    }

    @Override
    public void onResult(String hypothesis) {
        try {
            JSONObject json = new JSONObject(hypothesis);
            String text = json.optString("text", "").trim();
            if (!text.isEmpty()) {
                String clean = cleanText(text);
                if (committedText.length() > 0) committedText.append(" ");
                committedText.append(clean);
                currentPartial = "";
                saveDraft();
                updateDisplay();
            }
        } catch (JSONException ignored) {}
    }

    @Override
    public void onFinalResult(String hypothesis) {
        onResult(hypothesis);
    }

    private String cleanText(String raw) {
        String s = raw;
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

    private void updateDisplay() {
        runOnUiThread(() -> {
            StringBuilder sb = new StringBuilder();
            if (committedText.length() > 0) sb.append(committedText);
            if (!currentPartial.isEmpty()) {
                if (sb.length() > 0) sb.append(" ");
                sb.append("[").append(currentPartial).append("...]");
            }
            if (sb.length() == 0) {
                resultView.setText("Tap 'Start Speaking' and talk.\n\n(Auto-saves locally. Tap this box anytime to COPY).");
            } else {
                resultView.setText(sb.toString());
            }
        });
    }

    private void copyToClipboard() {
        String text = committedText.toString().trim();
        if (text.isEmpty()) return;
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText("VoiceVault", text);
        clipboard.setPrimaryClip(clip);
        Toast.makeText(this, "Copied to clipboard!", Toast.LENGTH_SHORT).show();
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

    private void setErrorState(String message) {
        runOnUiThread(() -> resultView.setText("Error: " + message));
    }

    @Override public void onError(Exception e) { setErrorState(e.getMessage()); }
    @Override public void onTimeout() {}

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (speechService != null) {
            speechService.stop();
            speechService.shutdown();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSIONS_REQUEST_RECORD_AUDIO && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            initModel();
        } else {
            finish();
        }
    }
                    }
