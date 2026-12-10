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

/** 酷我音乐：search.kuwo.cn 搜索 + antiserver 直链解析（免登录） */
public class KuwoSource implements Source {

    public String id() {
        return "kuwo";
    }

    public String label() {
        return "酷我音乐";
    }

    public String tag() {
        return "酷我";
    }

    private Map<String, String> headers() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("Referer", "https://www.kuwo.cn/");
        h.put("Origin", "https://www.kuwo.cn");
        return h;
    }

    public List<Track> search(String keyword, int size) throws Exception {
        String url = "http://search.kuwo.cn/r.s?all=" + Utils.enc(keyword)
                + "&ft=music&itemset=web_2013&client=kt&pn=0&rn=" + Math.max(size + 8, 20)
                + "&rformat=json&encoding=utf8&vipver=1&mobi=1";
        String txt = Utils.getText(url, headers());
        List<Track> out = new ArrayList<Track>();
        JSONObject root;
        try {
            root = new JSONObject(new JSONTokener(txt));
        } catch (Exception e) {
            return out;
        }
        JSONArray arr = root.optJSONArray("abslist");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String rid = o.optString("MUSICRID", "");
            if (rid.isEmpty()) rid = o.optString("DC_TARGETID", "");
            if (rid.isEmpty()) continue;
            if (!rid.startsWith("MUSIC_")) rid = "MUSIC_" + rid.replace("MUSIC_", "");

            Track t = new Track();
            t.sourceId = id();
            t.source = tag();
            t.sourceLabel = label();
            t.rid = rid;
            t.songName = Utils.clean(o.optString("SONGNAME", o.optString("NAME", "未知曲目")));
            t.singers = Utils.clean(o.optString("ARTIST", "未知艺人"));
            t.album = Utils.clean(o.optString("ALBUM", ""));

            long sec = 0;
            try {
                sec = Long.parseLong(o.optString("DURATION", "0"));
            } catch (Exception ignored) {
            }
            t.durationSec = sec;
            t.duration = Track.fmtDuration(sec);

            String ap = Utils.clean(o.optString("web_albumpic_short", ""));
            String arp = Utils.clean(o.optString("web_artistpic_short", ""));
            if (!ap.isEmpty()) t.coverUrl = "https://img1.kuwo.cn/star/albumcover/" + ap;
            else if (!arp.isEmpty()) t.coverUrl = "https://img1.kuwo.cn/star/starheads/" + arp;

            String fmts = o.optString("FORMATS", "");
            t.lossless = fmts.contains("FLAC") || fmts.contains("ALFLAC");
            if (fmts.contains("MP3H")) t.fileSize = "";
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
        String base = "https://antiserver.kuwo.cn/anti.s?type=convert_url&format=mp3&response=url&rid=" + Utils.enc(t.rid);
        String u = Utils.getText(base, headers()).trim();
        if (!u.startsWith("http")) throw new Exception("无法解析酷我播放地址");

        t.url = u;
        Object[] p = Utils.probe(u, headers());
        if (p != null) {
            t.ext = (String) p[0];
            long total = (Long) p[1];
            if (total > 0) t.fileSize = Utils.fmtMB(total);
            t.lossless = "flac".equals(t.ext) || "wav".equals(t.ext);
            // 酷我对 VIP 曲目只返回十几秒的试听片段（固定 ~180KB），标记为不可用以便回退
            if (total > 0 && total < 400000 && t.durationSec > 90) {
                throw new Exception("酷我仅提供试听片段");
            }
        }
        t.lyric = fetchLyric(t.rid.replace("MUSIC_", ""));
        t.resolved = true;
    }

    private String fetchLyric(String musicId) {
        try {
            Map<String, String> h = new HashMap<String, String>();
            h.put("Referer", "https://m.kuwo.cn/yinyue/" + musicId);
            String txt = Utils.getText("https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=" + Utils.enc(musicId), h);
            JSONObject root = new JSONObject(new JSONTokener(txt));
            JSONObject data = root.optJSONObject("data");
            if (data == null) return "";
            JSONArray list = data.optJSONArray("lrclist");
            if (list == null) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null) continue;
                double ts = o.optDouble("time", 0);
                String line = o.optString("lineLyric", "");
                if (line == null || line.trim().isEmpty()) continue;
                long total = (long) ts;
                java.util.Locale l = java.util.Locale.US;
                sb.append(String.format(l, "[%02d:%02d.%02d]", total / 60, total % 60, (long) ((ts - total) * 100)));
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}