package com.soundtrack.app;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Locale;
import java.util.Map;

/** 通用 HTTP / 文本 / 探测工具 */
public class Utils {

    public static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36";

    public static String md5(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                String h = Integer.toHexString(b & 0xff);
                if (h.length() == 1) sb.append('0');
                sb.append(h);
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    public static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }

    public static HttpURLConnection open(String url, Map<String, String> hdr, int connectMs, int readMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(connectMs);
        c.setReadTimeout(readMs);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "*/*");
        c.setRequestProperty("Accept-Encoding", "gzip");
        if (hdr != null) {
            for (Map.Entry<String, String> e : hdr.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        }
        return c;
    }

    public static String getText(String url, Map<String, String> hdr) throws Exception {
        HttpURLConnection c = open(url, hdr, 12000, 20000);
        int code = c.getResponseCode();
        if (code >= 400) {
            c.disconnect();
            throw new Exception("HTTP " + code);
        }
        InputStream in = c.getInputStream();
        String ce = c.getContentEncoding();
        if (ce != null && ce.toLowerCase(Locale.US).contains("gzip")) in = new java.util.zip.GZIPInputStream(in);
        byte[] raw = readAll(in);
        String body = new String(raw, "UTF-8");
        c.disconnect();
        return body;
    }

    /** 用 Range 探测真实类型与体积，返回 {ext, totalBytes}，失败返回 null */
    public static Object[] probe(String url, Map<String, String> hdr) {
        HttpURLConnection c = null;
        try {
            c = open(url, hdr, 12000, 15000);
            c.setRequestProperty("Range", "bytes=0-1");
            int code = c.getResponseCode();
            if (code >= 400) return null;
            String ct = c.getContentType();
            String cr = c.getHeaderField("Content-Range");
            long total = -1;
            if (cr != null && cr.contains("/")) {
                try {
                    total = Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
                } catch (Exception ignored) {
                }
            }
            if (total < 0) total = c.getContentLength();
            return new Object[]{extFrom(ct, url), total};
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public static String extFrom(String contentType, String url) {
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.US);
        if (ct.contains("mpeg") || ct.contains("mp3")) return "mp3";
        if (ct.contains("flac")) return "flac";
        if (ct.contains("mp4") || ct.contains("m4a") || ct.contains("aac")) return "m4a";
        if (ct.contains("wav")) return "wav";
        if (ct.contains("ogg") || ct.contains("opus")) return "ogg";
        String u = url == null ? "" : url.toLowerCase(Locale.US);
        for (String[] pair : new String[][]{{".flac", "flac"}, {".m4a", "m4a"}, {".aac", "m4a"}, {".wav", "wav"}, {".ogg", "ogg"}, {".mp3", "mp3"}}) {
            if (u.contains(pair[0])) return pair[1];
        }
        return "mp3";
    }

    public static String fmtMB(long bytes) {
        if (bytes <= 0) return "";
        return String.format(Locale.US, "%.2f MB", bytes / 1048576.0);
    }

    /** 结果排序打分：同名优先、整句包含其次，伴奏/片段/翻唱等降权 */
    private static final String[] BAD_WORDS = {
            "伴奏", "ktv", "片段", "翻唱", "cover", "铃声", "钢琴版", "吉他版",
            "纯音乐", "抖音版", "dj版", "加速版", "慢速版", "清唱", "demo"
    };

    public static int score(String name, String kw) {
        if (name == null) return -999;
        String n = name.toLowerCase(Locale.US).replace("\u00a0", " ").trim();
        String k = kw == null ? "" : kw.toLowerCase(Locale.US).trim();
        int s = 0;
        if (!k.isEmpty()) {
            if (n.equals(k)) s += 100;
            else if (n.startsWith(k)) s += 55;
            else if (n.contains(k)) s += 30;
        }
        for (String bad : BAD_WORDS) {
            if (n.contains(bad)) {
                s -= 80;
                break;
            }
        }
        return s;
    }

    public static String clean(String s) {
        if (s == null) return "";
        return s.replace("&nbsp;", " ").replace("\u00a0", " ").replaceAll("\\s+", " ").trim();
    }
}