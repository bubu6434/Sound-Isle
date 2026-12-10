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

/** 千千音乐（原百度音乐）：91q 官方接口，签名 md5，免登录 */
public class QianqianSource implements Source {

    private static final String APPID = "16073360";
    private static final String SECRET = "0b50b02fd0d73a9c4c8c3a781c30845f";

    public String id() {
        return "qianqian";
    }

    public String label() {
        return "千千音乐";
    }

    public String tag() {
        return "千千";
    }

    private Map<String, String> headers() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("Referer", "https://music.91q.com/player");
        h.put("from", "web");
        return h;
    }

    /** 参数按 key 排序拼 a=b&c=d，末尾拼密钥，再 md5 */
    private String sign(Map<String, String> params) {
        List<String> keys = new ArrayList<String>(params.keySet());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            if (i > 0) sb.append('&');
            sb.append(k).append('=').append(params.get(k));
        }
        sb.append(SECRET);
        return Utils.md5(sb.toString());
    }

    private String signedUrl(String base, Map<String, String> params) {
        params.put("timestamp", String.valueOf(System.currentTimeMillis() / 1000L));
        params.put("appid", APPID);
        String sg = sign(params);
        StringBuilder sb = new StringBuilder(base);
        sb.append('?');
        boolean first = true;
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (!first) sb.append('&');
            sb.append(e.getKey()).append('=').append(Utils.enc(e.getValue()));
            first = false;
        }
        sb.append("&sign=").append(sg);
        return sb.toString();
    }

    public List<Track> search(String keyword, int size) throws Exception {
        Map<String, String> p = new HashMap<String, String>();
        p.put("word", keyword);
        p.put("type", "1");
        p.put("pageNo", "1");
        p.put("pageSize", String.valueOf(Math.max(size + 4, 10)));
        String url = signedUrl("https://music.91q.com/v1/search", p);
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
        JSONArray arr = data.optJSONArray("typeTrack");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String tsid = o.optString("TSID", "");
            if (tsid.isEmpty()) continue;
            Track t = new Track();
            t.sourceId = id();
            t.source = tag();
            t.sourceLabel = label();
            t.rid = tsid;
            t.songName = Utils.clean(o.optString("title", "未知曲目"));
            StringBuilder singers = new StringBuilder();
            JSONArray artist = o.optJSONArray("artist");
            if (artist != null) {
                for (int j = 0; j < artist.length(); j++) {
                    JSONObject a = artist.optJSONObject(j);
                    if (a == null) continue;
                    String n = Utils.clean(a.optString("name", ""));
                    if (n.isEmpty()) continue;
                    if (singers.length() > 0) singers.append(", ");
                    singers.append(n);
                }
            }
            t.singers = singers.length() > 0 ? singers.toString() : "未知艺人";
            t.album = Utils.clean(o.optString("albumTitle", ""));
            t.coverUrl = o.optString("pic", "");
            long sec = 0;
            try {
                sec = (long) Double.parseDouble(o.optString("duration", "0"));
            } catch (Exception ignored) {
            }
            t.durationSec = sec;
            t.duration = Track.fmtDuration(sec);
            JSONObject raw = new JSONObject();
            try {
                raw.put("lyric", o.optString("lyric", ""));
                raw.put("payModel", o.optInt("pay_model", 0));
                raw.put("vip", o.optInt("isVip", 0));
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

    /** VIP 曲往后排，免会员能直接放的前排 */
    private static int rank(Track t, String kw) {
        int s = Utils.score(t.songName, kw);
        if (t.raw != null && t.raw.optInt("vip", 0) == 1) s -= 70;
        return s;
    }

    public void resolve(Track t) throws Exception {
        String[] rates = {"3000", "320", "128"};
        String last = "";
        for (String rate : rates) {
            Map<String, String> p = new HashMap<String, String>();
            p.put("TSID", t.rid);
            p.put("rate", rate);
            String url = signedUrl("https://music.91q.com/v1/song/tracklink", p);
            String txt;
            try {
                txt = Utils.getText(url, headers());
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
                last = "千千该曲无版权";
                continue;
            }
            String path = d.optString("path", "");
            if (path.isEmpty()) {
                JSONObject trail = d.optJSONObject("trail_audio_info");
                if (trail != null) path = trail.optString("path", "");
            }
            if (path.isEmpty() || !path.startsWith("http")) {
                last = "千千该曲需会员";
                continue;
            }
            t.url = path;
            Object[] pr = Utils.probe(path, headers());
            if (pr != null) {
                t.ext = (String) pr[0];
                long total = (Long) pr[1];
                if (total > 0) t.fileSize = Utils.fmtMB(total);
                t.lossless = "flac".equals(t.ext) || "wav".equals(t.ext);
            } else {
                t.ext = path.contains(".flac") ? "flac" : "mp3";
            }
            String lyricUrl = "";
            if (t.raw != null) lyricUrl = t.raw.optString("lyric", "");
            if (lyricUrl == null) lyricUrl = "";
            if (lyricUrl.startsWith("http") && (t.lyric == null || t.lyric.isEmpty())) {
                try {
                    t.lyric = Utils.getText(lyricUrl, headers());
                } catch (Exception ignored) {
                }
            }
            t.resolved = true;
            return;
        }
        throw new Exception(last.isEmpty() ? "千千该曲无法播放" : last);
    }
}