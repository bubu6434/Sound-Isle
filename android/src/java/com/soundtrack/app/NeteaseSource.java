package com.soundtrack.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 网易云音乐：搜索接口 + song/media/outer 外链（免登录，可放曲目有限） */
public class NeteaseSource implements Source {

    public String id() {
        return "netease";
    }

    public String label() {
        return "网易云音乐";
    }

    public String tag() {
        return "网易";
    }

    private Map<String, String> headers() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("Referer", "https://music.163.com/");
        h.put("Cookie", "appver=2.0.2; os=pc");
        return h;
    }

    public List<Track> search(String keyword, int size) throws Exception {
        String url = "http://music.163.com/api/search/get?s=" + Utils.enc(keyword)
                + "&type=1&limit=" + Math.max(size + 8, 20) + "&offset=0&total=true";
        String txt = Utils.getText(url, headers());
        List<Track> out = new ArrayList<Track>();
        JSONObject root = new JSONObject(txt);
        JSONObject result = root.optJSONObject("result");
        if (result == null) return out;
        JSONArray songs = result.optJSONArray("songs");
        if (songs == null) return out;
        for (int i = 0; i < songs.length(); i++) {
            JSONObject s = songs.optJSONObject(i);
            if (s == null) continue;

            Track t = new Track();
            t.sourceId = id();
            t.source = tag();
            t.sourceLabel = label();
            t.nid = s.optLong("id", 0);
            if (t.nid <= 0) continue;
            t.songName = Utils.clean(s.optString("name", "未知曲目"));

            StringBuilder sb = new StringBuilder();
            JSONArray artists = s.optJSONArray("artists");
            if (artists != null) {
                for (int k = 0; k < artists.length(); k++) {
                    JSONObject a = artists.optJSONObject(k);
                    if (a == null) continue;
                    String nm = a.optString("name");
                    if (nm.isEmpty()) continue;
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(nm);
                }
            }
            t.singers = sb.length() > 0 ? Utils.clean(sb.toString()) : "未知艺人";

            JSONObject album = s.optJSONObject("album");
            if (album != null) {
                t.album = Utils.clean(album.optString("name"));
                String pic = album.optString("picUrl", "");
                if (!pic.isEmpty()) t.coverUrl = pic;
            }

            long ms = s.optLong("duration", 0);
            if (ms > 0) {
                t.durationSec = ms / 1000;
                t.duration = Track.fmtDuration(t.durationSec);
            }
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
        String url = "https://music.163.com/song/media/outer/url?id=" + t.nid + ".mp3";
        String finalUrl = url;
        int code = 0;
        String ct = null;
        String cr = null;
        // 网易外链会 302 到 http://m*.music.126.net（跨协议），HttpURLConnection 不自动跟随，手动跟
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection c = Utils.open(finalUrl, headers(), 12000, 15000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Range", "bytes=0-1");
            code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || loc.isEmpty()) break;
                finalUrl = loc.startsWith("http") ? loc : "https://music.163.com" + loc;
                continue;
            }
            ct = c.getContentType();
            cr = c.getHeaderField("Content-Range");
            c.disconnect();
            break;
        }

        long total = -1;
        if (cr != null && cr.contains("/")) {
            try {
                total = Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
            } catch (Exception ignored) {
            }
        }

        if (code >= 400) throw new Exception("网易云该曲目不可播放（HTTP " + code + "）");
        if (ct != null && ct.toLowerCase(java.util.Locale.US).contains("html")) {
            throw new Exception("网易云该曲目无版权/仅会员可听");
        }
        if (total > 0 && total < 300000) throw new Exception("网易云该曲目仅提供试听片段");

        t.url = finalUrl;
        t.ext = Utils.extFrom(ct, finalUrl);
        if (total > 0) t.fileSize = Utils.fmtMB(total);
        t.lyric = fetchLyric(t.nid);
        t.resolved = true;
    }

    private String fetchLyric(long id) {
        try {
            String txt = Utils.getText("http://music.163.com/api/song/lyric?id=" + id + "&lv=1&kv=1&tv=-1", headers());
            JSONObject root = new JSONObject(txt);
            JSONObject lrc = root.optJSONObject("lrc");
            if (lrc == null) return "";
            return lrc.optString("lyric", "");
        } catch (Exception e) {
            return "";
        }
    }
}