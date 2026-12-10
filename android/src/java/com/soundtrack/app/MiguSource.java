package com.soundtrack.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 咪咕音乐：search_all.do 搜索，strategy/listen-url 解析 */
public class MiguSource implements Source {

    public String id() {
        return "migu";
    }

    public String label() {
        return "咪咕音乐";
    }

    public String tag() {
        return "咪咕";
    }

    public List<Track> search(String keyword, int size) throws Exception {
        String sw = "{\"song\": 1, \"album\": 0, \"singer\": 0, \"tagSong\": 1, \"mvSong\": 0, \"bestShow\": 1}";
        String url = "https://c.musicapp.migu.cn/v1.0/content/search_all.do?text=" + Utils.enc(keyword)
                + "&pageNo=1&pageSize=" + Math.max(size, 12) + "&isCopyright=1&sort=1&searchSwitch=" + Utils.enc(sw);
        JSONObject root = Migu.getJson(url, null);
        List<Track> out = new ArrayList<Track>();
        JSONObject data = root.optJSONObject("songResultData");
        if (data == null) return out;
        JSONArray arr = data.optJSONArray("result");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject sr = arr.optJSONObject(i);
            if (sr == null) continue;
            if (sr.optString("contentId").isEmpty() || sr.optString("copyrightId").isEmpty()) continue;

            Track t = new Track();
            t.sourceId = id();
            t.source = tag();
            t.sourceLabel = label();
            t.raw = sr;
            t.songName = Utils.clean(sr.optString("name", "未知曲目"));

            StringBuilder sb = new StringBuilder();
            JSONArray singers = sr.optJSONArray("singers");
            if (singers != null) {
                for (int k = 0; k < singers.length(); k++) {
                    JSONObject s = singers.optJSONObject(k);
                    if (s == null) continue;
                    String nm = s.optString("name");
                    if (nm.isEmpty()) continue;
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(nm);
                }
            }
            t.singers = sb.length() > 0 ? Utils.clean(sb.toString()) : "未知艺人";

            JSONArray albums = sr.optJSONArray("albums");
            if (albums != null && albums.length() > 0) {
                JSONObject a = albums.optJSONObject(0);
                if (a != null) t.album = Utils.clean(a.optString("name"));
            }

            JSONArray imgs = sr.optJSONArray("imgItems");
            if (imgs != null && imgs.length() > 0) {
                JSONObject im = imgs.optJSONObject(imgs.length() - 1);
                if (im != null) t.coverUrl = im.optString("img");
            }
            if (!t.coverUrl.isEmpty() && !t.coverUrl.startsWith("http")) {
                t.coverUrl = "https://d.musicapp.migu.cn" + t.coverUrl;
            }

            long best = 0;
            boolean lossless = false;
            for (String key : new String[]{"rateFormats", "newRateFormats", "audioFormats"}) {
                JSONArray fa = sr.optJSONArray(key);
                if (fa == null) continue;
                for (int k = 0; k < fa.length(); k++) {
                    JSONObject f = fa.optJSONObject(k);
                    if (f == null) continue;
                    String ft = f.optString("fileType", "").toLowerCase(java.util.Locale.US);
                    if (ft.contains("flac") || ft.contains("wav")) lossless = true;
                    String sz = f.optString("size", f.optString("androidSize", "0")).replace("MB", "").trim();
                    try {
                        double v = Double.parseDouble(sz);
                        if (v > 0) {
                            long bytes = (long) (v * 1048576);
                            if (sz.indexOf('.') < 0) bytes = (long) v; // 字节数
                            if (bytes > best) best = bytes;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            if (best > 0) t.fileSize = Utils.fmtMB(best);
            t.lossless = lossless;
            out.add(t);
        }

        final String kw = keyword;
        Collections.sort(out, new Comparator<Track>() {
            public int compare(Track a, Track b) {
                return Utils.score(b.songName, kw) - Utils.score(a.songName, kw);
            }
        });
        return out;
    }

    public void resolve(Track t) throws Exception {
        if (t.raw == null) throw new Exception("missing raw");
        Migu.Track r = Migu.resolve(t.raw);
        if (r == null || r.url == null || r.url.isEmpty()) throw new Exception("无法解析咪咕播放地址");
        t.url = r.url;
        if (!r.ext.isEmpty()) t.ext = r.ext;
        if (!r.fileSize.isEmpty()) t.fileSize = r.fileSize;
        if (!r.duration.isEmpty()) t.duration = r.duration;
        t.durationSec = r.durationSec;
        t.lossless = r.lossless;
        if (r.lyric != null && !r.lyric.isEmpty()) t.lyric = r.lyric;
        t.resolved = true;
    }
}