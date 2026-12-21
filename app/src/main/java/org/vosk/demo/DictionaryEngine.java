herepackage org.vosk.demo;

import android.content.Context;
import java.io.*;
import java.net.*;
import java.util.*;

public class DictionaryEngine {
    private static final String DICT_URL = "https://raw.githubusercontent.com/dwyl/english-words/master/words_alpha.txt";
    private final Set<String> wordSet = new HashSet<>(480000);
    private final File localFile;
    private volatile boolean isReady = false;

    public DictionaryEngine(Context ctx) {
        localFile = new File(ctx.getFilesDir(), "words_alpha.txt");
    }

    public boolean isLoaded() { return isReady; }

    public void initAsync(Runnable onLoaded) {
        new Thread(() -> {
            try {
                if (!localFile.exists() || localFile.length() < 1000000) downloadDict();
                try (BufferedReader br = new BufferedReader(new FileReader(localFile), 32768)) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String w = line.trim().toLowerCase();
                        if (!w.isEmpty()) wordSet.add(w);
                    }
                }
                isReady = true;
                if (onLoaded != null) onLoaded.run();
            } catch (Exception ignored) {}
        }).start();
    }

    private void downloadDict() throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(DICT_URL).openConnection();
        conn.setConnectTimeout(15000); conn.setReadTimeout(30000);
        try (InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(localFile)) {
            byte[] buf = new byte[8192]; int n;
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
        } finally { conn.disconnect(); }
    }

    // Must be PUBLIC so VoskActivity can call it
    public String cleanSentence(String sentence) {
        if (!isReady || sentence == null || sentence.isEmpty()) return sentence;
        String[] tokens = sentence.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String t : tokens) {
            String punc = "";
            while (!t.isEmpty() && ",.?!;:".indexOf(t.charAt(t.length() - 1)) != -1) {
                punc = t.charAt(t.length() - 1) + punc;
                t = t.substring(0, t.length() - 1);
            }
            String low = t.toLowerCase();
            if (t.length() >= 3 && t.matches("[a-zA-Z]+") && !wordSet.contains(low)) {
                String fix = findCloseWord(low);
                if (fix != null) t = Character.isUpperCase(t.charAt(0)) ? Character.toUpperCase(fix.charAt(0)) + fix.substring(1) : fix;
            }
            if (sb.length() > 0) sb.append(" ");
            sb.append(t).append(punc);
        }
        return sb.toString();
    }

    private String findCloseWord(String w) {
        for (int i = 0; i < w.length(); i++) {
            String del = w.substring(0, i) + w.substring(i + 1);
            if (wordSet.contains(del)) return del;
            for (char c : new char[]{'a','e','i','o','u','y','t','r','n','s'}) {
                String rep = w.substring(0, i) + c + w.substring(i + 1);
                if (wordSet.contains(rep)) return rep;
            }
        }
        return null;
    }
}
