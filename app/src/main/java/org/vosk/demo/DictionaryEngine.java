package org.vosk.demo;

import android.content.Context;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

public class DictionaryEngine {
    public interface ProgressCb { void onProgress(String msg); }

    private static final String DICT_URL = "https://raw.githubusercontent.com/dwyl/english-words/master/words_alpha.txt";
    private final Set<String> wordSet = new HashSet<>(480000);
    private final File localDict, macrosFile;
    private volatile boolean isReady = false;
    public JSONObject macrosObj = new JSONObject();

    public DictionaryEngine(Context ctx) {
        localDict = new File(ctx.getFilesDir(), "words_alpha.txt");
        macrosFile = new File(ctx.getFilesDir(), "voicevault_macros.json");
        loadMacros();
    }

    public boolean isLoaded() { return isReady; }

    public void initAsync(Runnable onLoaded) {
        new Thread(() -> {
            try {
                if (!localDict.exists() || localDict.length() < 1000000) downloadDict();
                try (BufferedReader br = new BufferedReader(new FileReader(localDict), 32768)) {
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

    public void deleteDict() {
        isReady = false; wordSet.clear();
        if (localDict.exists()) localDict.delete();
    }

    private void downloadDict() throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(DICT_URL).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(30000);
        try (InputStream is = c.getInputStream(); FileOutputStream fos = new FileOutputStream(localDict)) {
            byte[] b = new byte[8192]; int n;
            while ((n = is.read(b)) > 0) fos.write(b, 0, n);
        } finally { c.disconnect(); }
    }

    public void loadMacros() {
        try { macrosObj = new JSONObject(readFile(macrosFile)); } catch (Exception e) { macrosObj = new JSONObject(); }
        if (macrosObj.length() == 0) {
            try {
                macrosObj.put("sinnis", "SELinux"); macrosObj.put("you dead", "uDED");
                macrosObj.put("turmux", "Termux"); macrosObj.put("rupee sign", "₹"); macrosObj.put("arrow right", "->");
                saveMacros();
            } catch (Exception ignored) {}
        }
    }

    public void saveMacros() { writeFile(macrosFile, macrosObj.toString()); }

    public String cleanText(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        List<String> keys = new ArrayList<>();
        Iterator<String> it = macrosObj.keys();
        while (it.hasNext()) keys.add(it.next());
        keys.sort((a, b) -> b.length() - a.length());
        for (String k : keys) {
            s = s.replaceAll("(?i)\\b" + Pattern.quote(k) + "\\b", Matcher.quoteReplacement(macrosObj.optString(k)));
        }
        s = s.replaceAll("(?i)\\b(comma|karma|carma|calmer|coma)\\b", ",")
            .replaceAll("(?i)\\b(period|full stop)\\b", ".")
            .replaceAll("(?i)\\b(question mark)\\b", "?")
            .replaceAll("(?i)\\b(exclamation mark)\\b", "!")
            .replaceAll("(?i)\\b(new line)\\b", "\n")
            .replaceAll("(?i)\\b(uh+|um+|erm+)\\b", "")
            .replaceAll(" +([.,?!])", "$1").replaceAll(" +", " ").trim();
        if (isReady && !s.isEmpty()) s = cleanSentence(s);
        return s.length() > 0 ? Character.toUpperCase(s.charAt(0)) + s.substring(1) : s;
    }

    private String cleanSentence(String sentence) {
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
                String fix = findClose(low);
                if (fix != null) t = Character.isUpperCase(t.charAt(0)) ? Character.toUpperCase(fix.charAt(0)) + fix.substring(1) : fix;
            }
            if (sb.length() > 0) sb.append(" ");
            sb.append(t).append(punc);
        }
        return sb.toString();
    }

    private String findClose(String w) {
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

    public static String readFile(File f) {
        if (!f.exists()) return "";
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] d = new byte[(int) f.length()]; fis.read(d); return new String(d);
        } catch (IOException e) { return ""; }
    }

    public static void writeFile(File f, String s) {
        try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(s.getBytes()); } catch (IOException ignored) {}
    }

    public static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) { File[] k = f.listFiles(); if (k != null) for (File x : k) deleteRecursive(x); }
        f.delete();
    }

    public static void deleteDirContents(File d) {
        if (d != null && d.exists()) { File[] k = d.listFiles(); if (k != null) for (File x : k) deleteRecursive(x); }
    }

    public static File findVoskModelFolder(File dir) {
        if (!dir.exists()) return null;
        if (new File(dir, "conf").exists()) return dir;
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.isDirectory() && new File(k, "conf").exists()) return k;
        return null;
    }

    public static void downloadAndUnzip(String urlStr, File destDir, String label, ProgressCb cb) throws IOException {
        deleteRecursive(destDir); destDir.mkdirs();
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true); conn.setConnectTimeout(15000); conn.setReadTimeout(20000); conn.connect();
        long total = conn.getContentLengthLong(), readBytes = 0; int lastPct = -1;
        String destCanon = destDir.getCanonicalPath() + File.separator;
        try (InputStream is = conn.getInputStream(); ZipInputStream zis = new ZipInputStream(is)) {
            ZipEntry entry; byte[] buf = new byte[8192];
            while ((entry = zis.getNextEntry()) != null) {
                File out = new File(destDir, entry.getName());
                if (!out.getCanonicalPath().startsWith(destCanon)) throw new SecurityException("Bad zip");
                if (entry.isDirectory()) out.mkdirs();
                else {
                    if (out.getParentFile() != null) out.getParentFile().mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        int n;
                        while ((n = zis.read(buf)) > 0) {
                            fos.write(buf, 0, n); readBytes += n;
                            int pct = total > 0 ? (int) Math.min(100, (readBytes * 100) / total) : -1;
                            if (pct != lastPct && cb != null) {
                                lastPct = pct;
                                cb.onProgress(pct >= 0 ? label + " " + pct + "%" : (readBytes / (1024 * 1024)) + "MB");
                            }
                        }
                    }
                }
                zis.closeEntry();
            }
        } finally { conn.disconnect(); }
    }
}
