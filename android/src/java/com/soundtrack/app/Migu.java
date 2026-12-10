package com.soundtrack.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 咪咕音乐接口封装（移植自 musicdl 的 MiguMusicClient 核心逻辑）：
 * 1. search_all.do 搜索
 * 2. strategy/listen-url/h5/v2.4 解析播放地址（响应可能是加密的，需要按 seed+key 还原）
 */
public class Migu {

    public static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36";

    private static final byte[] MAGIC = {(byte) 0xAB, (byte) 0xCD, 0x01};
    private static final byte[] KEY = "Jk8qzuePiJ1qE3mDYhLQ3T73DtDoAhLP".getBytes();

    public static class Track {
        public String token = "";
        public String songName = "";
        public String singers = "";
        public String album = "";
        public String ext = "mp3";
        public String fileSize = "";
        public String duration = "";
        public long durationSec = 0;
        public String coverUrl = "";
        public String url = "";
        public String lyric = "";
        public boolean lossless = false;
    }

    /* ------------------------------------------------------------------ */
    /* HTTP helpers                                                       */
    /* ------------------------------------------------------------------ */
    private static HttpURLConnection open(String url, Map<String, String> extra) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(20000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "application/json, text/plain, */*");
        c.setRequestProperty("Origin", "https://h5.nf.migu.cn");
        c.setRequestProperty("Referer", "https://h5.nf.migu.cn/");
        c.setRequestProperty("ua", "Android_migu");
        c.setRequestProperty("version", "6.8.8");
        c.setRequestProperty("channel", "014021I");
        c.setRequestProperty("subchannel", "014021I");
        c.setRequestProperty("Accept-Encoding", "identity");
        if (extra != null) {
            for (Map.Entry<String, String> e : extra.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        }
        return c;
    }

    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static byte[] body(HttpURLConnection c) throws Exception {
        InputStream in = c.getInputStream();
        String enc = c.getContentEncoding();
        if (enc != null && enc.toLowerCase().contains("gzip")) in = new java.util.zip.GZIPInputStream(in);
        return readAll(in);
    }

    /** 咪咕部分接口返回加密体：前 3 字节魔数，第 4 字节 seed，其余逐字节 (b + seed - key[i]) & 0xFF */
    static byte[] decryptIfNeeded(byte[] raw, String signature) {
        boolean enc = "1".equals(signature)
                || (raw != null && raw.length > 4 && (raw[0] & 0xFF) == 0xAB && (raw[1] & 0xFF) == 0xCD && (raw[2] & 0xFF) == 0x01);
        if (!enc || raw == null || raw.length < 5) return raw;
        int seed = raw[3] & 0xFF;
        byte[] out = new byte[raw.length - 4];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) (((raw[4 + i] & 0xFF) + seed - (KEY[i % KEY.length] & 0xFF)) & 0xFF);
        }
        return out;
    }

    static JSONObject getJson(String url, Map<String, String> headers) throws Exception {
        HttpURLConnection c = open(url, headers);
        byte[] raw = body(c);
        String sig = c.getHeaderField("signature");
        c.disconnect();
        return new JSONObject(new String(decryptIfNeeded(raw, sig), "UTF-8"));
    }

    /* ------------------------------------------------------------------ */
    /* search                                                             */
    /* ------------------------------------------------------------------ */
    public static List<JSONObject> search(String keyword, int pageSize) throws Exception {
        String sw = "{\"song\": 1, \"album\": 0, \"singer\": 0, \"tagSong\": 1, \"mvSong\": 0, \"bestShow\": 1}";
        String url = "https://c.musicapp.migu.cn/v1.0/content/search_all.do?text=" + URLEncoder.encode(keyword, "UTF-8")
                + "&pageNo=1&pageSize=" + pageSize + "&isCopyright=1&sort=1&searchSwitch=" + URLEncoder.encode(sw, "UTF-8");
        JSONObject root = getJson(url, null);
        List<JSONObject> out = new ArrayList<JSONObject>();
        JSONObject data = root.optJSONObject("songResultData");
        if (data == null) return out;
        JSONArray arr = data.optJSONArray("result");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) out.add(o);
        }
        return out;
    }

    /* ------------------------------------------------------------------ */
    /* resolve playable url                                               */
    /* ------------------------------------------------------------------ */
    private static String fmtSize(JSONObject meta) {
        String s = meta.optString("size", meta.optString("androidSize", meta.optString("iosSize", "0")));
        s = s.replace("MB", "").trim();
        try {
            double v = Double.parseDouble(s);
            return String.format(java.util.Locale.US, "%.2f MB", v);
        } catch (Exception e) {
            return "";
        }
    }

    private static double sizeValue(JSONObject meta) {
        String s = meta.optString("size", meta.optString("androidSize", meta.optString("iosSize", "0")));
        s = s.replace("MB", "").trim();
        try {
            return Double.parseDouble(s);
        } catch (Exception e) {
            return 0;
        }
    }

    private static String extFrom(String contentType, String url) {
        String ct = contentType == null ? "" : contentType.toLowerCase();
        if (ct.contains("mpeg") || ct.contains("mp3")) return "mp3";
        if (ct.contains("flac")) return "flac";
        if (ct.contains("mp4") || ct.contains("m4a") || ct.contains("aac")) return "m4a";
        if (ct.contains("wav")) return "wav";
        if (ct.contains("ogg") || ct.contains("opus")) return "ogg";
        String u = url.toLowerCase();
        for (String[] pair : new String[][]{{".flac", "flac"}, {".m4a", "m4a"}, {".aac", "m4a"}, {".wav", "wav"}, {".ogg", "ogg"}, {".mp3", "mp3"}}) {
            if (u.contains(pair[0])) return pair[1];
        }
        return "mp3";
    }

    /** 用 Range 探测真实类型与体积；返回 {ext, totalBytes}，失败返回 null */
    static Object[] probe(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Referer", "https://music.migu.cn/");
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

    public static Track resolve(JSONObject sr) {
        Track t = new Track();
        String contentId = sr.optString("contentId");
        String copyrightId = sr.optString("copyrightId");
        if (contentId.isEmpty() || copyrightId.isEmpty()) return null;

        t.songName = sr.optString("name", sr.optString("songName", "未知曲目"));

        StringBuilder sb = new StringBuilder();
        JSONArray singers = sr.optJSONArray("singers");
        if (singers == null) singers = sr.optJSONArray("singerList");
        if (singers != null) {
            for (int i = 0; i < singers.length(); i++) {
                JSONObject s = singers.optJSONObject(i);
                if (s == null) continue;
                String name = s.optString("name");
                if (name.isEmpty()) continue;
                if (sb.length() > 0) sb.append(", ");
                sb.append(name);
            }
        }
        t.singers = sb.length() > 0 ? sb.toString() : "未知艺人";

        JSONArray albums = sr.optJSONArray("albums");
        if (albums != null && albums.length() > 0) {
            JSONObject a = albums.optJSONObject(0);
            if (a != null) t.album = a.optString("name");
        }
        if (t.album.isEmpty()) t.album = sr.optString("album");

        JSONArray imgs = sr.optJSONArray("imgItems");
        if (imgs != null && imgs.length() > 0) {
            JSONObject im = imgs.optJSONObject(imgs.length() - 1);
            if (im != null) t.coverUrl = im.optString("img");
        }
        if (t.coverUrl.isEmpty()) {
            for (String k : new String[]{"img3", "img2", "img1"}) {
                String v = sr.optString(k);
                if (!v.isEmpty()) {
                    t.coverUrl = v;
                    break;
                }
            }
        }
        if (!t.coverUrl.isEmpty() && !t.coverUrl.startsWith("http")) {
            t.coverUrl = "https://d.musicapp.migu.cn" + t.coverUrl;
        }

        // 收集可用音质，体积大的优先
        List<JSONObject> formats = new ArrayList<JSONObject>();
        for (String k : new String[]{"rateFormats", "newRateFormats", "audioFormats"}) {
            JSONArray a = sr.optJSONArray(k);
            if (a == null) continue;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) formats.add(o);
            }
        }
        Collections.sort(formats, new java.util.Comparator<JSONObject>() {
            public int compare(JSONObject a, JSONObject b) {
                return Double.compare(sizeValue(b), sizeValue(a));
            }
        });

        Map<String, String> hdr = new java.util.HashMap<String, String>();
        hdr.put("Content-Type", "application/json;charset=UTF-8");
        hdr.put("birth", "h5page");
        hdr.put("signature", "1");

        int tried = 0;
        for (JSONObject f : formats) {
            if (tried >= 4) break;
            String formatType = f.optString("formatType");
            String resourceType = f.optString("resourceType");
            if (formatType.isEmpty() || resourceType.isEmpty() || "Z3D".equals(formatType)) continue;
            tried++;
            try {
                String url = "https://c.musicapp.migu.cn/strategy/listen-url/h5/v2.4?contentId=" + URLEncoder.encode(contentId, "UTF-8")
                        + "&copyrightId=" + URLEncoder.encode(copyrightId, "UTF-8")
                        + "&resourceType=" + URLEncoder.encode(resourceType, "UTF-8")
                        + "&netType=01&toneFlag=" + URLEncoder.encode(formatType, "UTF-8")
                        + "&scene=&lowerQualityContentId=" + URLEncoder.encode(contentId, "UTF-8");
                JSONObject r = getJson(url, hdr);
                String dl = "";
                JSONObject data = r.optJSONObject("data");
                if (data != null) dl = data.optString("url");
                if (dl.isEmpty()) {
                    dl = "https://app.pd.nf.migu.cn/MIGUM3.0/v1.0/content/sub/listenSong.do?channel=mx&copyrightId="
                            + copyrightId + "&contentId=" + contentId + "&toneFlag=" + formatType
                            + "&resourceType=" + resourceType + "&userId=15548614588710179085069&netType=00";
                }
                dl = dl.replace("/MP3_128_16_Stero/", "/MP3_320_16_Stero/");
                if (!dl.startsWith("http")) continue;

                Object[] p = probe(dl);
                if (p == null) continue;
                t.url = dl;
                t.ext = (String) p[0];
                long total = (Long) p[1];
                if (total > 0) t.fileSize = String.format(java.util.Locale.US, "%.2f MB", total / 1048576.0);
                else t.fileSize = fmtSize(f);
                t.lossless = "flac".equals(t.ext) || "wav".equals(t.ext);

                if (data != null) {
                    JSONObject song = data.optJSONObject("song");
                    if (song != null) {
                        double dur = song.optDouble("duration", 0);
                        if (dur > 0) {
                            t.durationSec = (long) dur;
                            long s = (long) dur;
                            t.duration = String.format(java.util.Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
                            if (s < 3600) t.duration = String.format(java.util.Locale.US, "00:%02d:%02d", s / 60, s % 60);
                        }
                    }
                }
                break;
            } catch (Exception ignored) {
            }
        }

        // 歌词
        try {
            String lyricUrl = sr.optString("lyricUrl");
            if (lyricUrl != null && !lyricUrl.isEmpty()) {
                HttpURLConnection lc = (HttpURLConnection) new URL(lyricUrl).openConnection();
                lc.setConnectTimeout(8000);
                lc.setReadTimeout(8000);
                lc.setRequestProperty("User-Agent", UA);
                lc.setRequestProperty("Referer", "https://y.migu.cn/");
                if (lc.getResponseCode() < 400) {
                    t.lyric = new String(readAll(lc.getInputStream()), "UTF-8");
                }
                lc.disconnect();
            }
        } catch (Exception ignored) {
        }

        return t;
    }
}