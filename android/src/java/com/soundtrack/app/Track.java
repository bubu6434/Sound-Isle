package com.soundtrack.app;

import org.json.JSONObject;

/** 统一的曲目模型：搜索阶段只填元数据，播放/下载时再懒解析真实地址 */
public class Track {
    public String token = "";
    public String sourceId = "";
    public String source = "";        // 短标签：咪咕 / 酷我 / 网易
    public String sourceLabel = "";   // 完整名：咪咕音乐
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
    public boolean resolved = false;

    // 各源私有句柄
    public JSONObject raw;
    public String rid = "";
    public long nid = 0;

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("token", token);
        o.put("source", source);
        o.put("source_id", sourceId);
        o.put("source_label", sourceLabel);
        o.put("song_name", songName);
        o.put("singers", singers);
        o.put("album", album);
        o.put("ext", ext);
        o.put("file_size", fileSize);
        o.put("duration", duration);
        o.put("cover_url", coverUrl);
        o.put("has_lyric", lyric != null && !lyric.isEmpty());
        o.put("lossless", lossless);
        return o;
    }

    public static String fmtDuration(long sec) {
        if (sec <= 0) return "";
        long m = sec / 60, s = sec % 60;
        return String.format(java.util.Locale.US, "%d:%02d", m, s);
    }
}