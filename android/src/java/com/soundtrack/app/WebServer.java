package com.soundtrack.app;

import android.content.Context;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 极简本地 HTTP 服务：
 * 1. 多源搜索（咪咕 / 酷我 / 网易），结果逐源流式返回
 * 2. /api/home 首页推荐（自带推荐池，不依赖平台榜单）
 * 3. 播放地址懒解析：搜索只取元数据，点播时才解析真实地址
 */
public class WebServer {

    private final Context ctx;
    private final AssetManager assets;
    private final Map<String, Track> tracks = new ConcurrentHashMap<String, Track>();
    /* 封面缓存：换一批会换一批 token，但封面地址常重复，缓存后不再回源 */
    private static final Map<String, Object[]> COVER_CACHE =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<String, Object[]>(64, 0.75f, true));
    private static final java.util.concurrent.Semaphore COVER_GATE = new java.util.concurrent.Semaphore(6);
    private final Map<String, Map<String, Object>> downloads = new ConcurrentHashMap<String, Map<String, Object>>();
    private final Map<String, File> dlFiles = new ConcurrentHashMap<String, File>();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Map<String, Source> sourceMap = new LinkedHashMap<String, Source>();
    private int port = 5000;

    /* 推荐池：歌手 + 一句话标签 */
    private static final String[][] SINGERS = {
            {"周杰伦", "青春必听"}, {"林俊杰", "行走的CD"}, {"邓紫棋", "高音女王"},
            {"陈奕迅", "粤语情歌"}, {"周深", "空灵嗓音"}, {"毛不易", "平凡叙事"},
            {"薛之谦", "伤感情歌"}, {"五月天", "热血摇滚"}, {"张学友", "歌神经典"},
            {"李荣浩", "一人乐队"}, {"许嵩", "青春记忆"}, {"汪苏泷", "甜歌小王子"},
            {"王菲", "华语天后"}, {"孙燕姿", "治愈女声"}, {"朴树", "民谣诗人"},
            {"赵雷", "民谣歌手"}, {"beyond", "摇滚传奇"}, {"刘若英", "温暖陪伴"},
            {"梁静茹", "情歌天后"}, {"告五人", "独立乐队"}, {"单依纯", "新生代女声"},
            {"张杰", "实力男声"}, {"陶喆", "R&B教父"}, {"王力宏", "全能创作"},
            {"林宥嘉", "迷幻情歌"}, {"李宗盛", "人生百味"}, {"古巨基", "粤语情歌"},
            {"张国荣", "永远的哥哥"}, {"梅艳芳", "百变天后"}, {"罗大佑", "华语教父"},
            {"齐秦", "狼的时代"}, {"张信哲", "情歌王子"}, {"任贤齐", "对面的女孩"},
            {"周传雄", "黄昏记忆"}, {"张韶涵", "励志女声"}, {"蔡依林", "舞曲天后"},
            {"S.H.E", "少女时代"}, {"飞儿乐团", "华语乐队"}, {"苏打绿", "文艺摇滚"},
            {"南拳妈妈", "校园情歌"}, {"杨宗纬", "催泪男声"}, {"萧敬腾", "摇滚唱将"},
            {"田馥甄", "文艺女声"}, {"莫文蔚", "性感低音"}, {"那英", "大姐大"},
            {"韩红", "天亮了"}, {"老狼", "校园民谣"}, {"痛仰乐队", "公路摇滚"},
            {"万能青年旅店", "山海"}, {"逃跑计划", "夜空中最亮的星"}, {"陈粒", "民谣女声"},
            {"房东的猫", "轻民谣"}, {"李健", "音乐诗人"}, {"谭咏麟", "粤语金曲"},
            {"陈慧琳", "粤语流行"}, {"容祖儿", "粤语女声"}, {"卫兰", "粤语甜嗓"},
            {"Twins", "青春粤语"}, {"许廷铿", "新生代粤语"}, {"方大同", "灵魂R&B"},
            {"胡彦斌", "国风R&B"}, {"汪峰", "摇滚力量"}, {"许巍", "蓝莲花"},
            {"伍佰", "台语摇滚"}, {"动力火车", "高亢对唱"}, {"信乐团", "死了都要爱"},
            {"孙楠", "实力高音"}, {"刘惜君", "治愈女声"}, {"李宇春", "舞台女王"},
            {"张靓颖", "海豚音"}, {"张碧晨", "影视OST"}, {"郁可唯", "治愈女声"},
            {"于文文", "体面"}, {"徐佳莹", "创作女声"}, {"艾怡良", "灵魂嗓音"},
            {"蔡健雅", "都会女声"}, {"戴佩妮", "创作才女"}, {"陈雪凝", "网络情歌"},
            {"郭顶", "飞行器"}, {"郭静", "甜美女声"}, {"卢广仲", "台式民谣"},
            {"韦礼安", "创作歌手"}, {"张震岳", "台湾摇滚"}, {"梁咏琪", "粤语甜心"},
            {"郑秀文", "港乐天后"}, {"陈慧娴", "千千阙歌"}, {"叶倩文", "潇洒走一回"},
            {"林忆莲", "都市情歌"}, {"王杰", "沧桑浪子"}, {"林子祥", "男儿当自强"},
            {"谭维维", "摇滚女声"}, {"苏运莹", "野子"}, {"阿肆", "独立女声"},
            {"好妹妹乐队", "民谣组合"}, {"声音玩具", "独立摇滚"}, {"新裤子", "复古摇滚"},
            {"刺猬乐队", "独立摇滚"}, {"草东没有派对", "台北摇滚"}, {"落日飞车", "浪漫摇滚"},
            {"陈鸿宇", "民谣诗人"}, {"马頔", "南山南"}, {"宋冬野", "董小姐"},
            {"李志", "民谣现场"}, {"赵照", "当你老了"}, {"程璧", "诗歌民谣"},
            {"莫西子诗", "民谣原声"}, {"谢春花", "民谣女声"}, {"隔壁老樊", "沙哑情歌"},
            {"沈以诚", "治愈男声"}, {"周兴哲", "台式情歌"}, {"蔡琴", "低音天后"},
            {"徐小凤", "金曲歌后"}, {"潘越云", "经典女声"}, {"辛晓琪", "味道"},
            {"万芳", "新不了情"}, {"顺子", "回家"}, {"周华健", "朋友"},
            {"张宇", "用心良苦"}, {"游鸿明", "下沙"}, {"许美静", "城里的月光"},
            {"黄品源", "小薇"}, {"杜德伟", "粤语舞曲"}, {"庾澄庆", "音乐顽童"},
            {"童安格", "经典情歌"}, {"姜育恒", "再回首"}
    };

    /* 外文曲目：只做少量点缀，目标占推荐总量 5~10% */
    private static final String[][] FOREIGN = {
            {"Taylor Swift", "欧美流行"}, {"Ed Sheeran", "民谣流行"}, {"Coldplay", "英伦摇滚"},
            {"Adele", "灵魂女声"}, {"Bruno Mars", "复古放克"}, {"The Weeknd", "暗夜R&B"},
            {"Billie Eilish", "暗黑人声"}, {"Imagine Dragons", "燃系摇滚"}, {"Maroon 5", "流行乐队"},
            {"Linkin Park", "新金属"}, {"Michael Jackson", "流行之王"}, {"Queen", "传奇摇滚"},
            {"Celine Dion", "天籁高音"}, {"Backstreet Boys", "青春和声"}, {"Westlife", "情歌男团"},
            {"中島みゆき", "昭和歌姬"}, {"米津玄師", "日系创作"}, {"YOASOBI", "日系电子"},
            {"宇多田ヒカル", "J-pop天后"}, {"IU", "韩系甜嗓"}, {"BIGBANG", "K-pop经典"}
    };
    private static final int FOREIGN_RATIO = 12;
    private static final java.util.Set<String> HOME_USED_F = new java.util.HashSet<String>();
    private static int HOME_F_TICK = 0;

    public WebServer(Context c) {
        ctx = c.getApplicationContext();
        assets = ctx.getAssets();
        sourceMap.put("migu", new MiguSource());
        sourceMap.put("kuwo", new KuwoSource());
        sourceMap.put("netease", new NeteaseSource());
        sourceMap.put("qq", new QQSource());
        sourceMap.put("qianqian", new QianqianSource());
        sourceMap.put("kugou", new KugouSource());
    }

    public int start() {
        for (int p = 5000; p < 5100; p++) {
            try {
                final ServerSocket ss = new ServerSocket(p, 50, InetAddress.getByName("127.0.0.1"));
                port = p;
                Thread th = new Thread(new Runnable() {
                    public void run() {
                        while (true) {
                            try {
                                final Socket s = ss.accept();
                                pool.execute(new Runnable() {
                                    public void run() {
                                        handle(s);
                                    }
                                });
                            } catch (Exception e) {
                                break;
                            }
                        }
                    }
                });
                th.setDaemon(true);
                th.start();
                return p;
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    public int getPort() {
        return port;
    }

    /* ------------------------------------------------------------------ */
    /* request parsing                                                    */
    /* ------------------------------------------------------------------ */
    private void handle(Socket s) {
        try {
            s.setSoTimeout(120000);
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String line = br.readLine();
            if (line == null) {
                s.close();
                return;
            }
            String[] parts = line.split(" ");
            if (parts.length < 2) {
                s.close();
                return;
            }
            String method = parts[0];
            String target = parts[1];
            Map<String, String> headers = new HashMap<String, String>();
            String hl;
            while ((hl = br.readLine()) != null && !hl.isEmpty()) {
                int idx = hl.indexOf(':');
                if (idx > 0) headers.put(hl.substring(0, idx).trim().toLowerCase(Locale.US), hl.substring(idx + 1).trim());
            }
            int contentLen = 0;
            if (headers.containsKey("content-length")) {
                try {
                    contentLen = Integer.parseInt(headers.get("content-length"));
                } catch (Exception ignored) {
                }
            }
            String body = "";
            if (contentLen > 0) {
                char[] buf = new char[contentLen];
                int r = 0;
                while (r < contentLen) {
                    int n = br.read(buf, r, contentLen - r);
                    if (n < 0) break;
                    r += n;
                }
                body = new String(buf, 0, r);
            }
            route(s, method, target, headers, body);
        } catch (Exception e) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<String, String>();
        if (q == null || q.isEmpty()) return m;
        for (String kv : q.split("&")) {
            int i = kv.indexOf('=');
            try {
                if (i > 0) m.put(URLDecoder.decode(kv.substring(0, i), "UTF-8"), URLDecoder.decode(kv.substring(i + 1), "UTF-8"));
                else if (i < 0) m.put(URLDecoder.decode(kv, "UTF-8"), "");
            } catch (Exception ignored) {
            }
        }
        return m;
    }

    /* ------------------------------------------------------------------ */
    /* routing                                                            */
    /* ------------------------------------------------------------------ */
    /* ------------------------------------------------------------------ */
    /* 2.0.4 歌手歌单：和电脑端同一套口径                                  */
    /* 以上一屏这批为基准，保留约 45% 老面孔，其余换新；含外文时补 1 位     */
    /* ------------------------------------------------------------------ */
    private static final java.util.Random PL_RND = new java.util.Random();

    private void handlePlaylists(Socket s, OutputStream out, Map<String, String> qs) throws Exception {
        boolean wantForeign = !"0".equals(qs.get("foreign"));
        int n = 10;
        try {
            n = Integer.parseInt(qs.get("n"));
            n = Math.max(3, Math.min(12, n));
        } catch (Exception ignored) {
        }
        List<String> curNames = new ArrayList<String>();
        String curRaw = qs.get("current");
        if (curRaw != null && curRaw.length() > 0) {
            for (String x : curRaw.split(",")) {
                x = x.trim();
                if (x.length() > 0) curNames.add(x);
            }
            if (curNames.size() > n) curNames = new ArrayList<String>(curNames.subList(0, n));
        }
        java.util.Set<String> known = new java.util.HashSet<String>();
        for (String[] sg : SINGERS) known.add(sg[0]);
        List<String> curKnown = new ArrayList<String>();
        for (String c : curNames) if (known.contains(c)) curKnown.add(c);

        List<String[]> keep = new ArrayList<String[]>();
        if (!curKnown.isEmpty()) {
            int keepN = (int) Math.round(curKnown.size() * 0.45);
            keepN = Math.max(0, Math.min(curKnown.size(), keepN + (PL_RND.nextInt(2) == 0 ? 1 : 0)));
            List<String> tmp = new ArrayList<String>(curKnown);
            Collections.shuffle(tmp, PL_RND);
            for (int i = 0; i < keepN; i++) {
                String name = tmp.get(i);
                for (String[] sg : SINGERS) {
                    if (sg[0].equals(name)) {
                        keep.add(sg);
                        break;
                    }
                }
            }
        }

        java.util.Set<String> taken = new java.util.HashSet<String>(curNames);
        List<String[]> pool = new ArrayList<String[]>();
        for (String[] sg : SINGERS) if (!taken.contains(sg[0])) pool.add(sg);
        Collections.shuffle(pool, PL_RND);

        List<String[]> picks = new ArrayList<String[]>(keep);
        for (int i = 0; i < pool.size() && picks.size() < n; i++) picks.add(pool.get(i));

        if (wantForeign && n >= 6) {
            boolean hasForeign = false;
            for (String[] p : picks) {
                if (isForeignName(p[0])) {
                    hasForeign = true;
                    break;
                }
            }
            if (!hasForeign) {
                java.util.Set<String> keepNames = new java.util.HashSet<String>();
                for (String[] k : keep) keepNames.add(k[0]);
                List<Integer> slots = new ArrayList<Integer>();
                for (int i = 0; i < picks.size(); i++) if (!keepNames.contains(picks.get(i)[0])) slots.add(i);
                if (slots.isEmpty()) for (int i = 0; i < picks.size(); i++) slots.add(i);
                List<String[]> fpool = new ArrayList<String[]>();
                for (String[] f : FOREIGN) if (!taken.contains(f[0])) fpool.add(f);
                if (fpool.isEmpty()) for (String[] f : FOREIGN) fpool.add(f);
                if (!slots.isEmpty() && !fpool.isEmpty()) {
                    picks.set(slots.get(PL_RND.nextInt(slots.size())), fpool.get(PL_RND.nextInt(fpool.size())));
                }
            }
        }
        Collections.shuffle(picks, PL_RND);

        JSONArray arr = new JSONArray();
        for (String[] p : picks) {
            JSONObject o = new JSONObject();
            o.put("kw", p[0]);
            o.put("title", p[0]);
            o.put("desc", p[1]);
            arr.put(o);
        }
        JSONObject res = new JSONObject();
        res.put("playlists", arr);
        res.put("n", picks.size());
        res.put("pool", SINGERS.length);
        writeBody(out, 200, "OK", "application/json; charset=utf-8", res.toString().getBytes("UTF-8"));
        s.close();
    }

    private static boolean isForeignName(String name) {
        for (String[] f : FOREIGN) if (f[0].equals(name)) return true;
        return false;
    }

    private void route(Socket s, String method, String target, Map<String, String> headers, String body) throws Exception {
        OutputStream out = s.getOutputStream();
        String path = target, query = "";
        int qi = target.indexOf('?');
        if (qi >= 0) {
            path = target.substring(0, qi);
            query = target.substring(qi + 1);
        }
        Map<String, String> qs = parseQuery(query);

        if (path.equals("/") || path.equals("/index.html")) {
            sendAsset(s, out, "index.html", "text/html; charset=utf-8");
            return;
        }
        if (path.startsWith("/static/")) {
            sendAsset(s, out, path.substring("/static/".length()), mimeOf(path));
            return;
        }
        if (path.equals("/favicon.ico")) {
            writeHead(out, 204, "No Content", new String[]{"Connection: close"});
            s.close();
            return;
        }
        if (path.equals("/api/sources")) {
            JSONArray arr = new JSONArray();
            int i = 0;
            for (Map.Entry<String, Source> e : sourceMap.entrySet()) {
                JSONObject o = new JSONObject();
                o.put("id", e.getKey());
                o.put("label", e.getValue().label());
                o.put("short", e.getValue().tag());
                o.put("default", true);
                arr.put(o);
                i++;
            }
            writeBody(out, 200, "OK", "application/json; charset=utf-8", arr.toString().getBytes("UTF-8"));
            s.close();
            return;
        }
        if (path.equals("/api/home")) {
            handleHome(s, out, qs);
            return;
        }
        if (path.equals("/api/playlists")) {
            handlePlaylists(s, out, qs);
            return;
        }
        if (path.equals("/api/more")) {
            handleMore(s, out, qs);
            return;
        }
        if (path.equals("/api/active")) {
            writeBody(out, 200, "OK", "application/json; charset=utf-8",
                    "{\"active\":true}".getBytes("UTF-8"));
            s.close();
            return;
        }
        if (path.equals("/api/search")) {
            handleSearch(s, out, qs);
            return;
        }
        if (path.startsWith("/api/cover/")) {
            handleCover(s, out, path.substring("/api/cover/".length()));
            return;
        }
        if (path.startsWith("/api/stream/")) {
            handleStream(s, out, path.substring("/api/stream/".length()), headers);
            return;
        }
        if (path.startsWith("/api/lyric/")) {
            handleLyric(s, out, path.substring("/api/lyric/".length()));
            return;
        }
        if (path.equals("/api/download") && "POST".equalsIgnoreCase(method)) {
            handleDownloadStart(out, body);
            s.close();
            return;
        }
        if (path.startsWith("/api/download/") && path.endsWith("/progress")) {
            String id = path.substring("/api/download/".length(), path.length() - "/progress".length());
            handleDownloadProgress(s, out, id);
            return;
        }
        if (path.startsWith("/api/file/")) {
            handleFile(s, out, path.substring("/api/file/".length()));
            return;
        }
        writeBody(out, 404, "Not Found", "text/plain; charset=utf-8", "not found".getBytes("UTF-8"));
        s.close();
    }

    /* ------------------------------------------------------------------ */
    /* token registry + lazy resolve                                      */
    /* ------------------------------------------------------------------ */
    /** 按来源挑合适的 Referer，避免三方 CDN 403 */
    private static String refFor(String u) {
        String s = u == null ? "" : u;
        if (s.contains("kugou.com")) return "https://www.kugou.com/";
        if (s.contains("qqmusic") || s.contains("y.qq.com")) return "https://y.qq.com/";
        if (s.contains("dmhmusic") || s.contains("91q.com")) return "https://music.91q.com/";
        if (s.contains("kuwo.cn")) return "https://www.kuwo.cn/";
        if (s.contains("126.net")) return "https://music.163.com/";
        return "https://music.migu.cn/";
    }

    private String register(Track t) {
        if (tracks.size() > 3000) tracks.clear();
        String token = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        t.token = token;
        tracks.put(token, t);
        return token;
    }

    private void ensureResolved(Track t) throws Exception {
        if (t.resolved && t.url != null && !t.url.isEmpty()) return;
        synchronized (t) {
            if (t.resolved && t.url != null && !t.url.isEmpty()) return;
            String firstErr = null;
            Source src = sourceMap.get(t.sourceId);
            if (src != null) {
                try {
                    src.resolve(t);
                    if (t.url != null && !t.url.isEmpty()) return;
                } catch (Exception e) {
                    firstErr = e.getMessage();
                }
            }
            // 兜底：这首歌在当前源放不了（无版权/试听片段），换其它源找同名版本
            String kw = t.songName + " " + t.singers;
            String n0 = Utils.clean(t.songName).toLowerCase(Locale.US);
            for (Source alt : sourceMap.values()) {
                if (alt == src) continue;
                try {
                    List<Track> cands = alt.search(kw, 6);
                    for (Track c : cands) {
                        String n1 = Utils.clean(c.songName).toLowerCase(Locale.US);
                        if (n1.isEmpty() || n0.isEmpty()) continue;
                        if (!n1.contains(n0) && !n0.contains(n1)) continue;
                        try {
                            alt.resolve(c);
                            if (c.url == null || c.url.isEmpty()) continue;
                            t.url = c.url;
                            if (c.ext != null && !c.ext.isEmpty()) t.ext = c.ext;
                            if (c.fileSize != null && !c.fileSize.isEmpty()) t.fileSize = c.fileSize;
                            if (c.duration != null && !c.duration.isEmpty()) t.duration = c.duration;
                            if (c.lyric != null && !c.lyric.isEmpty() && (t.lyric == null || t.lyric.isEmpty())) t.lyric = c.lyric;
                            t.resolved = true;
                            return;
                        } catch (Exception ignored) {
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            throw new Exception(firstErr == null ? "没有可播放的版本" : firstErr);
        }
    }

    /* ------------------------------------------------------------------ */
    /* home recommendations: 自建推荐池 + 进程内缓存 + 续播补货            */
    /* ------------------------------------------------------------------ */
    private static final Object HOME_LOCK = new Object();
    private static final List<Track> HOME_CACHE = new ArrayList<Track>();
    private static final java.util.Set<String> HOME_KEYS = new java.util.HashSet<String>();
    private static final java.util.Set<String> HOME_USED = new java.util.HashSet<String>();
    private static volatile boolean HOME_WARMING = false;
    private static final int HOME_CAP = 120;

    private static String trackKey(Track t) {
        String s = (t.songName + "|" + t.singers).toLowerCase(Locale.US);
        s = s.replaceAll("（[^）]*）", "").replaceAll("\\([^)]*\\)", "");
        s = s.replaceAll("[\\s\\-_·、,，&]", "");
        return s;
    }

    /** 补货：挑没搜过的歌手跑一轮，结果进缓存（按歌名+歌手去重） */
    private static final String[] REC_BLOCK = {
            "伴奏", "纯音乐", "纯享", "钢琴版", "钢琴曲", "演奏版", "轻音乐",
            "无人声", "消音", "instrumental", "karaoke", "off vocal", "backing track"};

    /** 2.0.6：伴奏、纯音乐这类不进首页推荐；搜索接口不受影响 */
    private static boolean recBlocked(String name) {
        if (name == null) return false;
        String s = name.toLowerCase(Locale.US);
        for (String kw : REC_BLOCK) {
            if (s.contains(kw)) return true;
        }
        return false;
    }
    private void homeFillAsync(final int wantSingers, final long timeoutSec) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                homeFill(wantSingers, timeoutSec);
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void homeFill(int wantSingers, long timeoutSec) {
        synchronized (HOME_LOCK) {
            if (HOME_WARMING) return;
            HOME_WARMING = true;
        }
        try {
            List<String[]> singerPool = new ArrayList<String[]>();
            List<String[]> chosen;
            synchronized (HOME_LOCK) {
                for (String[] sg : SINGERS) {
                    if (!HOME_USED.contains(sg[0])) singerPool.add(sg);
                }
                if (singerPool.size() < wantSingers) {
                    HOME_USED.clear();
                    singerPool.clear();
                    Collections.addAll(singerPool, SINGERS);
                }
                Collections.shuffle(singerPool);
                int take = Math.min(wantSingers, singerPool.size());
                chosen = new ArrayList<String[]>(singerPool.subList(0, take));
                for (String[] sg : chosen) HOME_USED.add(sg[0]);
                /* 每 FOREIGN_RATIO 个席位混 1 位外文歌手 ≈ 8% */
                int tick = HOME_F_TICK;
                HOME_F_TICK = tick + chosen.size();
                if (chosen.size() >= 2 && (tick == 0 || (tick / FOREIGN_RATIO) != (HOME_F_TICK / FOREIGN_RATIO))) {
                    List<String[]> fp = new ArrayList<String[]>();
                    for (String[] sg : FOREIGN) if (!HOME_USED_F.contains(sg[0])) fp.add(sg);
                    if (fp.isEmpty()) {
                        HOME_USED_F.clear();
                        Collections.addAll(fp, FOREIGN);
                    }
                    String[] pf = fp.get(new java.util.Random().nextInt(fp.size()));
                    chosen.set(chosen.size() - 1, pf);
                    HOME_USED_F.add(pf[0]);
                }
            }

            final List<Source> srcs = new ArrayList<Source>(sourceMap.values());
            final int startLen;
            synchronized (HOME_LOCK) { startLen = HOME_CACHE.size(); }
            /* 2.0.5：一轮凑够这么多首就收工，不再死等最慢的源 */
            final int need = Math.max(8, 14 - startLen);
            final CountDownLatch latch = new CountDownLatch(chosen.size());
            for (int i = 0; i < chosen.size(); i++) {
                final String kw = chosen.get(i)[0];
                final Source src = srcs.get(i % srcs.size());
                pool.execute(new Runnable() {
                    public void run() {
                        try {
                            List<Track> list = src.search(kw, 2);   /* 2.0.6：每位歌手只取 2 首，搜得快、歌手更分散 */
                            if (list != null && !list.isEmpty()) {
                                /* 2.0.5：拿到就写池子，谁先回来谁先上屏 */
                                synchronized (HOME_LOCK) {
                                    int n = 0;
                                    for (Track t : list) {
                                        if (n >= 2) break;   /* 2.0.6：首页同一歌手最多 2 席 */
                                        String key = trackKey(t);
                                        if (HOME_KEYS.contains(key)) continue;
                                        HOME_KEYS.add(key);
                                        if (recBlocked(t.songName)) continue;   /* 2.0.6：伴奏 / 纯音乐不进推荐 */
                                        if (t.token == null || t.token.isEmpty()) register(t);
                                        HOME_CACHE.add(t);
                                        n++;
                                    }
                                    while (HOME_CACHE.size() > HOME_CAP) {
                                        HOME_CACHE.remove(0);
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        } finally {
                            latch.countDown();
                        }
                    }
                });
            }
            /* 2.0.5：只等到「够数」或「到点」，到点没回来的线程继续在后台补 */
            long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
            while (System.currentTimeMillis() < deadline) {
                boolean done;
                synchronized (HOME_LOCK) {
                    done = latch.getCount() == 0 || (HOME_CACHE.size() - startLen) >= need;
                }
                if (done) break;
                Thread.sleep(100);
            }
        } catch (Exception ignored) {
        } finally {
            synchronized (HOME_LOCK) {
                HOME_WARMING = false;
            }
        }
    }

    /** 启动后台预热首页推荐池，避免首次打开干等 */
    public void prewarm() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    /* 2.0.5：首轮 6 位歌手、15 秒封顶；够了就不跑第二轮 */
                    homeFill(8, 15);   /* 2.0.6：首轮 8 位歌手，保证首屏歌手不扎堆 */
                    Thread.sleep(1500);
                    synchronized (HOME_LOCK) {
                        if (HOME_CACHE.size() >= 24) return;
                    }
                    homeFill(4, 15);
                } catch (Exception ignored) {
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private static final java.util.regex.Pattern FOREIGN_RE =
            java.util.regex.Pattern.compile("[A-Za-z]{3,}|[\\u3040-\\u30ff]|[\\uac00-\\ud7af]");

    /** 外文判定：拉丁字母/日文假名/韩文谚文 */
    private static boolean isForeign(Track t) {
        String s = (t.songName == null ? "" : t.songName) + " " + (t.singers == null ? "" : t.singers);
        if (FOREIGN_RE.matcher(s).find()) return true;
        String sg = t.singers == null ? "" : t.singers;
        for (String[] f : FOREIGN) {
            if (sg.contains(f[0])) return true;   // 日文汉字名靠名单兜底
        }
        return false;
    }

    /** 同一歌手最多占 per 个席位，避免首页被一两位歌手刷屏 */
    private static List<Track> spread(List<Track> items, int n, int per) {
        List<Track> out = new ArrayList<Track>();
        java.util.Map<String, Integer> cnt = new java.util.HashMap<String, Integer>();
        for (Track t : items) {
            String k = t.singers == null ? "" : t.singers.trim();
            int c = cnt.containsKey(k) ? cnt.get(k) : 0;
            if (c >= per) continue;
            cnt.put(k, c + 1);
            out.add(t);
            if (out.size() >= n) break;
        }
        return out;
    }

    /** 取 n 首，并按 quota 定量混入外文（位置随机），保证外文占比稳定在 ~8% 且不成串 */
    private static List<Track> mixForeign(List<Track> items, int n, int quota) {
        List<Track> foreign = new ArrayList<Track>();
        List<Track> local = new ArrayList<Track>();
        for (Track t : items) {
            if (isForeign(t)) foreign.add(t); else local.add(t);
        }
        foreign = spread(foreign, n, 2);
        local = spread(local, n, 2);
        int take = Math.max(0, Math.min(Math.min(quota, foreign.size()), Math.max(0, n - 1)));
        java.util.Random rnd = new java.util.Random();
        List<Track> out = new ArrayList<Track>(local.subList(0, Math.min(n - take, local.size())));
        Collections.shuffle(foreign);
        for (int i = 0; i < take; i++) out.add(rnd.nextInt(out.size() + 1), foreign.get(i));
        if (take == 0) return out.size() > n ? new ArrayList<Track>(out.subList(0, n)) : out;
        if (out.size() < n) {
            for (Track t : foreign) {
                if (out.size() >= n) break;
                if (!out.contains(t)) out.add(t);
            }
        }
        return out.size() > n ? new ArrayList<Track>(out.subList(0, n)) : out;
    }

    private static int foreignQuota(int n) {
        return n >= 12 ? 1 : (new java.util.Random().nextDouble() < n / 12.0 ? 1 : 0);
    }

    /** 首页给「关注的歌手」配到约 33% 席位（12 首里 4 首），均匀铺开，不动唯一那首外文 */
    private static List<Track> boostFav(List<Track> picks, List<Track> pool, List<String> favs) {
        if (favs == null || favs.isEmpty() || picks.isEmpty()) return picks;
        int n = picks.size();
        int target = Math.max(1, Math.min((int) (n * 0.4), (int) Math.round(n * 0.35)));

        java.util.Set<String> seen = new java.util.HashSet<String>();
        int have = 0;
        int foreignCount = 0;
        int foreignIdx = -1;
        for (int i = 0; i < n; i++) {
            Track t = picks.get(i);
            seen.add(t.token);
            if (isFav(t, favs)) have++;
            if (isForeign(t)) { foreignCount++; foreignIdx = i; }
        }
        int need = target - have;
        if (need <= 0) return picks;

        List<Track> cands = new ArrayList<Track>();
        for (Track t : pool) {
            if (cands.size() >= need) break;
            if (seen.contains(t.token) || !isFav(t, favs)) continue;
            cands.add(t);
            seen.add(t.token);
        }

        List<Integer> slots = new ArrayList<Integer>();
        for (int i = 0; i < n; i++) {
            if (isFav(picks.get(i), favs)) continue;
            if (foreignCount == 1 && i == foreignIdx) continue;
            slots.add(i);
        }
        need = Math.min(Math.min(need, cands.size()), slots.size());
        if (need <= 0) return picks;

        double step = slots.size() / (double) need;
        java.util.Random rnd = new java.util.Random();
        List<Track> out = new ArrayList<Track>(picks);
        for (int k = 0; k < need; k++) {
            int lo = (int) Math.round(k * step);
            int hi = Math.max(lo, (int) Math.round((k + 1) * step) - 1);
            hi = Math.min(hi, slots.size() - 1);
            int idx = slots.get(lo + rnd.nextInt(Math.max(1, hi - lo + 1)));
            out.set(idx, cands.get(k));
        }
        return out;
    }

    private static boolean isFav(Track t, List<String> favs) {
        String sg = t.singers == null ? "" : t.singers;
        for (String f : favs) { if (f.length() > 0 && sg.contains(f)) return true; }
        return false;
    }

    private List<Track> pickUnseen(java.util.Set<String> seen, int n, boolean wantForeign) {
        List<Track> fresh = new ArrayList<Track>();
        synchronized (HOME_LOCK) {
            for (Track t : HOME_CACHE) {
                if (!seen.contains(t.token)) fresh.add(t);
            }
        }
        Collections.shuffle(fresh);
        fresh = mixForeign(fresh, n, wantForeign ? foreignQuota(n) : 0);
        return fresh.size() > n ? new ArrayList<Track>(fresh.subList(0, n)) : fresh;
    }

    private void handleHome(Socket s, OutputStream out, Map<String, String> qs) throws Exception {
        boolean wantForeign = !("0".equals(qs.get("foreign")));
        int cached;
        synchronized (HOME_LOCK) { cached = HOME_CACHE.size(); }
        if (cached < 12) homeFillAsync(4, 16);   // 缓存不够就后台补，请求立刻返回现有内容

        List<Track> snap;
        synchronized (HOME_LOCK) { snap = new ArrayList<Track>(HOME_CACHE); }
        Collections.shuffle(snap);

        JSONArray daily = new JSONArray();
        List<Track> dailyPicks = mixForeign(snap, 12, wantForeign ? 1 : 0);
        String favRaw = qs.get("fav");
        if (favRaw != null && favRaw.trim().length() > 0) {
            List<String> favs = new ArrayList<String>();
            for (String one : favRaw.split(",")) {
                String v = one.trim();
                if (v.length() > 0 && favs.size() < 8) favs.add(v);
            }
            dailyPicks = boostFav(dailyPicks, snap, favs);
        }
        for (int i = 0; i < dailyPicks.size(); i++) {
            daily.put(dailyPicks.get(i).toJson());
        }

        List<String[]> singers = new ArrayList<String[]>();
        Collections.addAll(singers, SINGERS);
        Collections.shuffle(singers);
        /* 9 华语 + 1 外文 ≈ 10% */
        int plLocal = wantForeign ? 9 : 10;
        List<String[]> pl = new ArrayList<String[]>(singers.subList(0, Math.min(plLocal, singers.size())));
        if (wantForeign) {
            pl.add(new java.util.Random().nextInt(8), FOREIGN[new java.util.Random().nextInt(FOREIGN.length)]);
        }
        JSONArray playlists = new JSONArray();
        for (int i = 0; i < Math.min(10, pl.size()); i++) {
            JSONObject o = new JSONObject();
            o.put("kw", pl.get(i)[0]);
            o.put("title", pl.get(i)[0]);
            o.put("desc", pl.get(i)[1]);
            playlists.put(o);
        }

        JSONObject root = new JSONObject();
        root.put("daily", daily);
        root.put("playlists", playlists);
        root.put("cached", snap.size());
        root.put("warming", HOME_WARMING);
        writeBody(out, 200, "OK", "application/json; charset=utf-8", root.toString().getBytes("UTF-8"));
        s.close();
    }

    private void handleMore(Socket s, OutputStream out, Map<String, String> qs) throws Exception {
        boolean wantForeign = !("0".equals(qs.get("foreign")));
        java.util.Set<String> seen = new java.util.HashSet<String>();
        String raw = qs.containsKey("seen") ? qs.get("seen") : "";
        if (raw != null && raw.length() > 0) {
            for (String tk : raw.split(",")) {
                if (tk != null && tk.trim().length() > 0) seen.add(tk.trim());
            }
        }
        int n = 6;
        try {
            if (qs.containsKey("n")) n = Math.max(1, Math.min(12, Integer.parseInt(qs.get("n").trim())));
        } catch (Exception ignored) {
        }

        List<Track> picks = pickUnseen(seen, n, wantForeign);
        if (picks.size() < n) {
            homeFillAsync(3, 14);          // 后台补，不在续播请求里干等
            picks = pickUnseen(seen, n, wantForeign);
        }
        int cached;
        synchronized (HOME_LOCK) { cached = HOME_CACHE.size(); }

        JSONArray arr = new JSONArray();
        for (Track t : picks) arr.put(t.toJson());
        JSONObject root = new JSONObject();
        root.put("tracks", arr);
        root.put("cached", cached);
        root.put("warming", HOME_WARMING);
        root.put("idle", picks.isEmpty());
        writeBody(out, 200, "OK", "application/json; charset=utf-8", root.toString().getBytes("UTF-8"));
        s.close();
    }

    /* ------------------------------------------------------------------ */
    /* multi-source search (SSE)                                          */
    /* ------------------------------------------------------------------ */
    private void handleSearch(Socket s, OutputStream out, Map<String, String> qs) throws Exception {
        String q = qs.containsKey("q") ? qs.get("q").trim() : "";
        String wanted = qs.containsKey("sources") ? qs.get("sources") : "";

        List<Source> sel = new ArrayList<Source>();
        if (wanted == null || wanted.isEmpty()) {
            sel.addAll(sourceMap.values());
        } else {
            for (String id : wanted.split(",")) {
                Source src = sourceMap.get(id.trim());
                if (src != null) sel.add(src);
            }
            if (sel.isEmpty()) sel.addAll(sourceMap.values());
        }

        writeHead(out, 200, "OK", new String[]{
                "Content-Type: text/event-stream; charset=utf-8",
                "Cache-Control: no-cache",
                "Connection: close"
        });
        out.write("retry: 10000\n\n".getBytes("UTF-8"));
        out.flush();
        if (q.isEmpty()) {
            sseSend(out, null, "done", "{\"count\":0}");
            s.close();
            return;
        }

        final Object lock = new Object();
        final AtomicInteger total = new AtomicInteger(0);
        final CountDownLatch latch = new CountDownLatch(sel.size());
        for (final Source src : sel) {
            JSONObject start = new JSONObject();
            start.put("source", src.id());
            start.put("label", src.label());
            sseSend(out, lock, "source_start", start.toString());

            pool.execute(new Runnable() {
                public void run() {
                    int count = 0;
                    try {
                        List<Track> list = src.search(q, 10);
                        for (Track t : list) {
                            if (count >= 8) break;
                            try {
                                register(t);
                                sseSend(out, lock, "result", t.toJson().toString());
                                count++;
                            } catch (Exception ignored) {
                            }
                        }
                    } catch (Exception e) {
                        try {
                            JSONObject o = new JSONObject();
                            o.put("source", src.id());
                            o.put("message", String.valueOf(e.getMessage()));
                            sseSend(out, lock, "source_error", o.toString());
                        } catch (Exception ignored) {
                        }
                    } finally {
                        try {
                            sseSend(out, lock, "source_done", "{\"source\":\"" + src.id() + "\",\"count\":" + count + ",\"timed_out\":false}");
                        } catch (Exception ignored) {
                        }
                        total.addAndGet(count);
                        latch.countDown();
                    }
                }
            });
        }
        latch.await(30, TimeUnit.SECONDS);
        sseSend(out, lock, "done", "{\"count\":" + total.get() + "}");
        s.close();
    }

    /* ------------------------------------------------------------------ */
    /* lyric                                                              */
    /* ------------------------------------------------------------------ */
    private void handleLyric(Socket s, OutputStream out, String token) throws Exception {
        Track t = tracks.get(token);
        if (t != null && (t.lyric == null || t.lyric.isEmpty())) {
            try {
                ensureResolved(t);
            } catch (Exception ignored) {
            }
        }
        JSONObject o = new JSONObject();
        o.put("lyric", t == null || t.lyric == null ? "" : t.lyric);
        writeBody(out, 200, "OK", "application/json; charset=utf-8", o.toString().getBytes("UTF-8"));
        s.close();
    }

    private void handleCover(Socket s, OutputStream out, String token) throws Exception {
        Track t = tracks.get(token);
        if (t == null || t.coverUrl == null || t.coverUrl.isEmpty()) {
            writeHead(out, 404, "Not Found", new String[]{"Connection: close"});
            s.close();
            return;
        }
        String key = t.coverUrl;
        byte[] hit;
        String hitType;
        synchronized (COVER_CACHE) {
            Object[] v = COVER_CACHE.get(key);
            hit = v == null ? null : (byte[]) v[0];
            hitType = v == null ? null : (String) v[1];
        }
        if (hit != null) {
            writeHead(out, 200, "OK", new String[]{"Content-Type: " + (hitType == null ? "image/jpeg" : hitType),
                    "Cache-Control: max-age=86400", "Content-Length: " + hit.length, "Connection: close"});
            out.write(hit);
            out.flush();
            s.close();
            return;
        }
        // 只允许少量并发回源，避免一次换一批把连接池和上游都占满
        boolean got = COVER_GATE.tryAcquire(4, java.util.concurrent.TimeUnit.SECONDS);
        if (!got) {
            writeHead(out, 404, "Not Found", new String[]{"Connection: close"});
            s.close();
            return;
        }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(key).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", Utils.UA);
            c.setRequestProperty("Referer", "https://music.migu.cn/");
            int code = c.getResponseCode();
            String ct = c.getContentType();
            if (ct == null) ct = "image/jpeg";
            if (code >= 400) {
                writeHead(out, 404, "Not Found", new String[]{"Connection: close"});
                s.close();
                return;
            }
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            InputStream in = c.getInputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            byte[] data = bo.toByteArray();
            synchronized (COVER_CACHE) {
                if (COVER_CACHE.size() > 200) COVER_CACHE.clear();
                COVER_CACHE.put(key, new Object[]{data, ct});
            }
            writeHead(out, 200, "OK", new String[]{"Content-Type: " + ct,
                    "Cache-Control: max-age=86400", "Content-Length: " + data.length, "Connection: close"});
            out.write(data);
            out.flush();
            s.close();
        } catch (Exception e) {
            try {
                writeHead(out, 404, "Not Found", new String[]{"Connection: close"});
                s.close();
            } catch (Exception ignored) {
            }
        } finally {
            if (c != null) c.disconnect();
            COVER_GATE.release();
        }
    }

    /* ------------------------------------------------------------------ */
    /* stream (lazy resolve)                                              */
    /* ------------------------------------------------------------------ */
    private void handleStream(Socket s, OutputStream out, String token, Map<String, String> headers) throws Exception {
        Track t = tracks.get(token);
        if (t == null) {
            writeBody(out, 404, "Not Found", "text/plain; charset=utf-8", "expired".getBytes("UTF-8"));
            s.close();
            return;
        }
        try {
            ensureResolved(t);
        } catch (Exception e) {
            String msg = "解析失败: " + e.getMessage();
            writeBody(out, 502, "Bad Gateway", "text/plain; charset=utf-8", msg.getBytes("UTF-8"));
            s.close();
            return;
        }
        HttpURLConnection c = (HttpURLConnection) new URL(t.url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", Utils.UA);
        c.setRequestProperty("Referer", refFor(t.url));
        String range = headers.get("range");
        if (range != null) c.setRequestProperty("Range", range);
        int code = c.getResponseCode();
        if (code >= 400) {
            writeHead(out, code, "Error", new String[]{"Connection: close"});
            s.close();
            c.disconnect();
            return;
        }
        String ct = c.getContentType();
        if (ct == null || ct.toLowerCase(Locale.US).contains("octet-stream")) {
            String e = t.ext == null ? "" : t.ext.toLowerCase(Locale.US);
            if ("flac".equals(e)) ct = "audio/flac";
            else if ("m4a".equals(e) || "aac".equals(e)) ct = "audio/mp4";
            else if ("wav".equals(e)) ct = "audio/wav";
            else if ("ogg".equals(e)) ct = "audio/ogg";
            else ct = "audio/mpeg";
        }
        List<String> h = new ArrayList<String>();
        h.add("Content-Type: " + ct);
        h.add("Accept-Ranges: bytes");
        h.add("Cache-Control: no-store");
        h.add("Connection: close");
        if (c.getHeaderField("Content-Range") != null) h.add("Content-Range: " + c.getHeaderField("Content-Range"));
        if (c.getHeaderField("Content-Length") != null) h.add("Content-Length: " + c.getHeaderField("Content-Length"));
        writeHead(out, code, code == 206 ? "Partial Content" : "OK", h.toArray(new String[0]));
        InputStream in = c.getInputStream();
        byte[] buf = new byte[32768];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (Exception ignored) {
        }
        c.disconnect();
        s.close();
    }

    /* ------------------------------------------------------------------ */
    /* downloads                                                          */
    /* ------------------------------------------------------------------ */
    private void handleDownloadStart(OutputStream out, String body) throws Exception {
        String token = "";
        try {
            token = new JSONObject(body).optString("token");
        } catch (Exception ignored) {
        }
        final Track t = tracks.get(token);
        if (t == null) {
            writeBody(out, 200, "OK", "application/json; charset=utf-8",
                    "{\"error\":\"曲目已过期，请重新搜索\"}".getBytes("UTF-8"));
            return;
        }
        try {
            ensureResolved(t);
        } catch (Exception e) {
            JSONObject err = new JSONObject();
            err.put("error", "无法下载：" + e.getMessage());
            writeBody(out, 200, "OK", "application/json; charset=utf-8", err.toString().getBytes("UTF-8"));
            return;
        }

        final String id = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Map<String, Object> rec = new ConcurrentHashMap<String, Object>();
        rec.put("status", "starting");
        rec.put("downloaded", 0L);
        rec.put("total", 0L);
        rec.put("name", t.songName + " - " + t.singers);
        downloads.put(id, rec);

        File dir = ctx.getExternalFilesDir("downloads");
        if (dir == null) dir = new File(ctx.getFilesDir(), "downloads");
        if (!dir.exists()) dir.mkdirs();
        final File target = new File(dir, safeName(t.songName + " - " + t.singers) + "." + t.ext);
        dlFiles.put(id, target);

        final Map<String, Object> recRef = rec;
        pool.execute(new Runnable() {
            public void run() {
                download(id, t, target, recRef);
            }
        });

        JSONObject o = new JSONObject();
        o.put("download_id", id);
        writeBody(out, 200, "OK", "application/json; charset=utf-8", o.toString().getBytes("UTF-8"));
    }

    private void download(String id, Track t, File target, Map<String, Object> rec) {
        try {
            rec.put("status", "downloading");
            HttpURLConnection c = (HttpURLConnection) new URL(t.url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", Utils.UA);
            c.setRequestProperty("Referer", refFor(t.url));
            int code = c.getResponseCode();
            if (code >= 400) throw new Exception("HTTP " + code);
            long total = c.getContentLength();
            rec.put("total", total > 0 ? total : 0L);
            InputStream in = new BufferedInputStream(c.getInputStream());
            FileOutputStream fos = new FileOutputStream(target);
            byte[] buf = new byte[32768];
            long done = 0;
            long lastTick = System.currentTimeMillis();
            long lastBytes = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                done += n;
                rec.put("downloaded", done);
                long now = System.currentTimeMillis();
                if (now - lastTick > 400) {
                    long speed = (long) ((done - lastBytes) / ((now - lastTick) / 1000.0));
                    rec.put("speed", speed);
                    lastTick = now;
                    lastBytes = done;
                }
            }
            fos.close();
            in.close();
            c.disconnect();
            rec.put("status", "done");
            rec.put("downloaded", done);
            if (!rec.containsKey("total") || ((Long) rec.get("total")) == 0L) rec.put("total", done);
        } catch (Exception e) {
            rec.put("status", "error");
            rec.put("message", String.valueOf(e.getMessage()));
        }
    }

    private void handleDownloadProgress(Socket s, OutputStream out, String id) throws Exception {
        writeHead(out, 200, "OK", new String[]{
                "Content-Type: text/event-stream; charset=utf-8",
                "Cache-Control: no-cache",
                "Connection: close"
        });
        out.write("retry: 10000\n\n".getBytes("UTF-8"));
        out.flush();
        while (true) {
            Map<String, Object> rec = downloads.get(id);
            if (rec == null) {
                sseSend(out, null, "error", "{\"message\":\"unknown download\"}");
                break;
            }
            JSONObject o = new JSONObject();
            for (Map.Entry<String, Object> e : rec.entrySet()) {
                try {
                    o.put(e.getKey(), e.getValue());
                } catch (Exception ignored) {
                }
            }
            sseSend(out, null, "progress", o.toString());
            Object st = rec.get("status");
            if ("done".equals(st) || "error".equals(st)) break;
            Thread.sleep(300);
        }
        s.close();
    }

    private void handleFile(Socket s, OutputStream out, String id) throws Exception {
        File f = dlFiles.get(id);
        Map<String, Object> rec = downloads.get(id);
        if (f == null || rec == null || !"done".equals(rec.get("status")) || !f.exists()) {
            writeBody(out, 404, "Not Found", "text/plain; charset=utf-8", "not ready".getBytes("UTF-8"));
            s.close();
            return;
        }
        String name = URLEncoder.encode(f.getName(), "UTF-8").replace("+", "%20");
        writeHead(out, 200, "OK", new String[]{
                "Content-Type: application/octet-stream",
                "Content-Length: " + f.length(),
                "Content-Disposition: attachment; filename*=UTF-8''" + name,
                "Connection: close"
        });
        InputStream in = new java.io.FileInputStream(f);
        byte[] buf = new byte[32768];
        int n;
        try {
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception ignored) {
        }
        in.close();
        s.close();
    }

    /* ------------------------------------------------------------------ */
    /* low-level io                                                       */
    /* ------------------------------------------------------------------ */
    private void sendAsset(Socket s, OutputStream out, String name, String mime) throws Exception {
        try {
            InputStream in = assets.open(name);
            byte[] data = Utils.readAll(in);
            writeBody(out, 200, "OK", mime, data);
        } catch (Exception e) {
            writeBody(out, 404, "Not Found", "text/plain; charset=utf-8", "not found".getBytes("UTF-8"));
        }
        s.close();
    }

    private static String mimeOf(String path) {
        String p = path.toLowerCase(Locale.US);
        if (p.endsWith(".css")) return "text/css; charset=utf-8";
        if (p.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (p.endsWith(".html")) return "text/html; charset=utf-8";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".woff2")) return "font/woff2";
        return "application/octet-stream";
    }

    private static void writeHead(OutputStream out, int code, String reason, String[] headers) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        for (String h : headers) sb.append(h).append("\r\n");
        sb.append("\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
        out.flush();
    }

    private static void writeBody(OutputStream out, int code, String reason, String mime, byte[] data) throws Exception {
        writeHead(out, code, reason, new String[]{
                "Content-Type: " + mime,
                "Content-Length: " + data.length,
                "Connection: close"
        });
        out.write(data);
        out.flush();
    }

    private static void sseSend(OutputStream out, Object lock, String event, String data) throws Exception {
        if (lock != null) {
            synchronized (lock) {
                out.write(("event: " + event + "\ndata: " + data + "\n\n").getBytes("UTF-8"));
                out.flush();
            }
        } else {
            out.write(("event: " + event + "\ndata: " + data + "\n\n").getBytes("UTF-8"));
            out.flush();
        }
    }

    private static String safeName(String s) {
        String r = s.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (r.isEmpty()) r = "track";
        return r.length() > 90 ? r.substring(0, 90) : r;
    }
}