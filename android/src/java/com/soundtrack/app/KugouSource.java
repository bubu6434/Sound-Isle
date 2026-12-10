package com.soundtrack.app;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 酷狗音乐：songsearch 搜索 + m.kugou playInfo / trackercdn 解析（免费曲可播） */
public class KugouSource implements Source {

    public String id() {
        return "kugou";
    }

    public String label() {
        return "酷狗音乐";
    }

    public String tag() {
        return "酷狗";
    }

    private Map<String, String> headers() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("Referer", "https://www.kugou.com/");
        return h;
    }

    public List<Track> search(String keyword, int size) throws Exception {
        String url = "https://songsearch.kugou.com/song_search_v2?format=json&keyword=" + Utils.enc(keyword)
                + "&platform=WebFilter&page=1&pagesize=" + Math.max(size + 8, 20);
        String txt = Utils.getText(url, headers());
        List<Track> out = new ArrayList<Track>();
        JSONObject root;
        try {
            root = new JSONObject(new JSONTokener(txt));
        } catch (Exception e) {
            return out;
        }
        JSONObject data = root.optJSONObject("data");
        if (data == null) return out;
        JSONArray arr = data.optJSONArray("lists");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String hash = o.optString("FileHash", "");
            if (hash.isEmpty()) continue;
            Track t = new Track();
            t.sourceId = id();
            t.source = tag();
            t.sourceLabel = label();
            t.rid = hash;
            t.songName = Utils.clean(o.optString("SongName", "未知曲目"));
            String singer = o.optString("SingerName", "");
            if (singer.isEmpty()) {
                JSONArray si = o.optJSONArray("Singers");
                if (si != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int j = 0; j < si.length(); j++) {
                        JSONObject a = si.optJSONObject(j);
                        if (a == null) continue;
                        String n = Utils.clean(a.optString("name", ""));
                        if (n.isEmpty()) continue;
                        if (sb.length() > 0) sb.append(", ");
                        sb.append(n);
                    }
                    singer = sb.toString();
                }
            }
            t.singers = Utils.clean(singer).isEmpty() ? "未知艺人" : Utils.clean(singer);
            t.album = Utils.clean(o.optString("AlbumName", ""));

            long sec = 0;
            try {
                sec = Long.parseLong(o.optString("Duration", "0"));
            } catch (Exception ignored) {
            }
            t.durationSec = sec;
            t.duration = Track.fmtDuration(sec);

            String img = o.optString("Image", "");
            if (img != null && !img.isEmpty()) t.coverUrl = img.replace("{size}", "300");

            String ext = o.optString("ExtName", "");
            if (ext != null && ext.toLowerCase(java.util.Locale.US).contains("flac")) {
                t.lossless = true;
                t.ext = "flac";
            }
            JSONObject raw = new JSONObject();
            try {
                raw.put("album_id", o.optString("AlbumID", ""));
                raw.put("vip", o.optInt("Privilege", 0));
            } catch (Exception ignored) {
            }
            t.raw = raw;
            out.add(t);
        }
        final String kw = keyword;
        Collections.sort(out, new Comparator<Track>() {
            public int compare(Track a, Track b) {
                return rank(b, kw) - rank(a, kw);
            }
        });
        return out;
    }

    /** 会员曲（Privilege>=10）往后排，免费曲优先展示 */
    private static int rank(Track t, String kw) {
        int s = Utils.score(t.songName, kw);
        if (t.raw != null && t.raw.optInt("vip", 0) >= 10) s -= 70;
        return s;
    }

    public void resolve(Track t) throws Exception {
        String url = "";
        // 1) 移动端 playInfo：免费曲直接给地址，会员曲 url 为空
        try {
            String api = "https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=" + Utils.enc(t.rid);
            String txt = Utils.getText(api, headers());
            JSONObject o = new JSONObject(new JSONTokener(txt));
            String u = o.optString("url", "");
            if (u != null && u.startsWith("http")) url = u;
        } catch (Exception ignored) {
        }
        // 2) tracker CDN 兜底（同样只对免费曲有效）
        if (url.isEmpty()) {
            try {
                String key = Utils.md5(t.rid + "kgcloudv2");
                String api = "https://trackercdn.kugou.com/i/v2/?cdnBackup=1&behavior=play&pid=1&cmd=21&appid=1001&hash="
                        + Utils.enc(t.rid) + "&key=" + key;
                String txt = Utils.getText(api, headers());
                JSONObject o = new JSONObject(new JSONTokener(txt));
                Object u = o.opt("url");
                if (u instanceof JSONArray && ((JSONArray) u).length() > 0) {
                    String s = ((JSONArray) u).optString(0, "");
                    if (s.startsWith("http")) url = s;
                } else if (u instanceof String && ((String) u).startsWith("http")) {
                    url = (String) u;
                }
            } catch (Exception ignored) {
            }
        }
        if (url.isEmpty()) throw new Exception("酷狗该曲需会员");

        t.url = url;
        Object[] p = Utils.probe(url, headers());
        if (p != null) {
            t.ext = (String) p[0];
            long total = (Long) p[1];
            if (total > 0) t.fileSize = Utils.fmtMB(total);
            t.lossless = "flac".equals(t.ext) || "wav".equals(t.ext);
            if (total > 0 && total < 400000 && t.durationSec > 90) throw new Exception("酷狗仅提供试听片段");
        }
        t.resolved = true;
    }
}