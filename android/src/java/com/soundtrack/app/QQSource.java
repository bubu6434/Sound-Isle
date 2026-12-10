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

/** QQ音乐：smartbox 搜索（免登录）+ vkeys 公开接口解析播放地址 */
public class QQSource implements Source {

    public String id() {
        return "qq";
    }

    public String label() {
        return "QQ音乐";
    }

    public String tag() {
        return "QQ";
    }

    private Map<String, String> headers() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("Referer", "https://y.qq.com/");
        h.put("Origin", "https://y.qq.com");
        return h;
    }

    public List<Track> search(String keyword, int size) throws Exception {
        String url = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?key=" + Utils.enc(keyword)
                + "&format=json&inCharset=utf8&outCharset=utf-8";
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
        JSONObject song = data.optJSONObject("song");
        if (song == null) return out;
        JSONArray arr = song.optJSONArray("itemlist");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String mid = o.optString("mid", "");
            if (mid.isEmpty()) continue;
            Track t = new Track();
            t.sourceId = id();
            t.source = tag();
            t.sourceLabel = label();
            t.rid = mid;
            t.songName = Utils.clean(o.optString("name", "未知曲目"));
            t.singers = Utils.clean(o.optString("singer", "未知艺人"));
            t.ext = "m4a";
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
        // quality: 4=191k m4a, 6=128k mp3, 3=96k m4a
        String[] qs = {"4", "6", "3"};
        String last = "";
        for (String q : qs) {
            String api = "https://api.vkeys.cn/music/tencent/song/link?mid=" + Utils.enc(t.rid) + "&quality=" + q;
            String txt;
            try {
                txt = Utils.getText(api, headers());
            } catch (Exception e) {
                last = e.getMessage();
                continue;
            }
            JSONObject root;
            try {
                root = new JSONObject(new JSONTokener(txt));
            } catch (Exception e) {
                continue;
            }
            JSONObject d = root.optJSONObject("data");
            if (d == null) {
                last = root.optString("message", "QQ 无可用播放地址");
                continue;
            }
            String u = d.optString("url", "");
            if (u.isEmpty() || !u.startsWith("http")) {
                last = root.optString("message", "QQ 无可用播放地址");
                continue;
            }
            t.url = u;
            t.lyric = "";
            Object[] p = Utils.probe(u, headers());
            if (p != null) {
                t.ext = (String) p[0];
                long total = (Long) p[1];
                if (total > 0) t.fileSize = Utils.fmtMB(total);
                t.lossless = "flac".equals(t.ext) || "wav".equals(t.ext);
            }
            t.resolved = true;
            return;
        }
        throw new Exception(last.isEmpty() ? "QQ 该曲暂无免费地址" : last);
    }
}