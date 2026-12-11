'''
Function:
    A modern web-based music search / download / player powered by musicdl.

    The hard, slow part of musicdl is search: for every track it resolves the real
    audio URL (network round-trips), which is why a naive blocking call feels frozen.
    This server never blocks on that. It drives musicdl's per-result `_search` itself,
    watches the shared result list grow, and streams every track to the browser the
    instant it is resolved (Server-Sent Events). A per-source watchdog abandons any
    source that hangs, so one stuck platform can never freeze the whole UI.

Author:
    Built on top of CharlesPikachu/musicdl.
'''
import os
import re
import time
import uuid
import json
import random
import queue
import threading
import requests
from flask import Flask, request, Response, jsonify, send_from_directory, stream_with_context

from musicdl import musicdl


# ---------------------------------------------------------------------------
# configuration
# ---------------------------------------------------------------------------
HERE = os.path.dirname(os.path.abspath(__file__))
STATIC_DIR = os.environ.get('SOUNDTRACK_STATIC_DIR') or os.path.join(HERE, 'static')
# 桌面版会通过环境变量把下载目录指向程序旁边（只读安装目录下也能写）
DOWNLOAD_DIR = os.environ.get('SOUNDTRACK_DOWNLOAD_DIR') or os.path.join(HERE, 'downloads')
os.makedirs(DOWNLOAD_DIR, exist_ok=True)

# 多源：六个源全部默认开启（酷狗较慢，但能补不少版权曲）
SUPPORTED_SOURCES = {
    'MiguMusicClient':     {'label': '咪咕音乐', 'short': '咪咕',    'default': True},
    'KuwoMusicClient':     {'label': '酷我音乐', 'short': '酷我',    'default': True},
    'NeteaseMusicClient':  {'label': '网易云音乐', 'short': '网易',   'default': True},
    'QQMusicClient':       {'label': 'QQ音乐',   'short': 'QQ',      'default': True},
    'QianqianMusicClient': {'label': '千千音乐', 'short': '千千',    'default': True},
    'KugouMusicClient':    {'label': '酷狗音乐', 'short': '酷狗',    'default': True},
}
SOURCE_ORDER = ['MiguMusicClient', 'KuwoMusicClient', 'NeteaseMusicClient',
                'QQMusicClient', 'QianqianMusicClient', 'KugouMusicClient']

SEARCH_SIZE_PER_SOURCE = 8       # how many tracks to try to resolve per source
PER_SOURCE_TIMEOUT = 35          # seconds before a hanging source is abandoned
# 单个源的个别参数：酷狗解析地址特别慢（每首 10-20s），条数要少、时间要给够
PER_SOURCE_OVERRIDE = {
    'KugouMusicClient': {'size': 3, 'timeout': 80},
    'NeteaseMusicClient': {'size': 6, 'timeout': 45},
    'QQMusicClient': {'size': 6, 'timeout': 45},
}


def source_cfg(source):
    size = PER_SOURCE_OVERRIDE.get(source, {}).get('size', SEARCH_SIZE_PER_SOURCE)
    timeout = PER_SOURCE_OVERRIDE.get(source, {}).get('timeout', PER_SOURCE_TIMEOUT)
    return size, timeout
RESULT_EXT_TO_MIME = {
    'mp3': 'audio/mpeg', 'flac': 'audio/flac', 'wav': 'audio/wav',
    'm4a': 'audio/mp4', 'aac': 'audio/aac', 'ape': 'audio/x-ape', 'ogg': 'audio/ogg',
}


# ---------------------------------------------------------------------------
# musicdl client manager (one MusicClient, lazily built, holds all sources)
# ---------------------------------------------------------------------------
class ClientManager:
    def __init__(self):
        self._lock = threading.Lock()
        self._mc = None

    def _build(self):
        cfg = {}
        for s in SUPPORTED_SOURCES:
            size, _tmo = source_cfg(s)
            cfg[s] = {'search_size_per_source': size, 'disable_print': True}
        return musicdl.MusicClient(music_sources=list(SUPPORTED_SOURCES.keys()),
                                   init_music_clients_cfg=cfg)

    def client(self, source):
        with self._lock:
            if self._mc is None:
                self._mc = self._build()
        return self._mc.music_clients[source]


MANAGER = ClientManager()


# ---------------------------------------------------------------------------
# in-memory registry: token -> resolved track (so play/download need no re-search)
# ---------------------------------------------------------------------------
class TrackRegistry:
    def __init__(self):
        self._lock = threading.Lock()
        self._tracks = {}

    def add(self, song_info, source):
        token = uuid.uuid4().hex[:16]
        client = MANAGER.client(source)
        headers = dict(getattr(client, 'default_download_headers', {}) or {})
        headers.update(dict(getattr(song_info, 'default_download_headers', {}) or {}))
        cookies = dict(getattr(client, 'default_download_cookies', {}) or {})
        cookies.update(dict(getattr(song_info, 'default_download_cookies', {}) or {}))
        with self._lock:
            self._tracks[token] = {
                'song_info': song_info,
                'source': source,
                'headers': headers,
                'cookies': cookies,
            }
        return token

    def get(self, token):
        with self._lock:
            return self._tracks.get(token)


REGISTRY = TrackRegistry()


class _NullProgress:
    '''A no-op stand-in for rich.Progress so we can call musicdl's `_search`
    without rendering anything to a terminal.'''
    def add_task(self, *a, **k): return 0
    def update(self, *a, **k): pass
    def advance(self, *a, **k): pass
    def __getattr__(self, _): return lambda *a, **k: None


def _track_payload(song_info, token):
    '''Serialize a SongInfo into the minimal JSON the frontend needs.'''
    def s(v):
        return '' if v is None else str(v)
    ext = s(song_info.ext).lower().lstrip('.')
    return {
        'token': token,
        'source': SUPPORTED_SOURCES.get(s(song_info.source), {}).get('short', s(song_info.source)),
        'source_label': SUPPORTED_SOURCES.get(s(song_info.source), {}).get('label', s(song_info.source)),
        'song_name': s(song_info.song_name) or '未知曲目',
        'singers': s(song_info.singers) or '未知艺人',
        'album': s(song_info.album),
        'ext': ext,
        'file_size': s(song_info.file_size),
        'duration': s(song_info.duration),
        'cover_url': s(song_info.cover_url),
        'has_lyric': bool(getattr(song_info, 'lyric', None)),
        'lossless': ext in {'flac', 'wav', 'ape', 'alac'},
    }


# ---------------------------------------------------------------------------
# streaming search: drive musicdl per result, emit each track as it resolves
# ---------------------------------------------------------------------------
def search_stream(keyword, sources):
    '''Generator yielding SSE messages. Every source runs concurrently; each
    resolved track is pushed the moment musicdl appends it to its result list.'''
    out = queue.Queue()
    seen_identifiers = set()
    seen_lock = threading.Lock()
    active = {'n': 0}

    def emit(event, data):
        out.put(f'event: {event}\ndata: {json.dumps(data, ensure_ascii=False)}\n\n')

    def run_source(source):
        try:
            client = MANAGER.client(source)
            progress = _NullProgress()
            try:
                search_urls = client._constructsearchurls(keyword=keyword, rule={}, request_overrides={})
            except Exception as err:
                emit('source_error', {'source': source, 'message': str(err)})
                return
            buckets = [[] for _ in search_urls]
            threads = []
            for i, url in enumerate(search_urls):
                t = threading.Thread(
                    target=_safe_search,
                    args=(client, keyword, url, buckets[i], progress),
                    daemon=True,
                )
                t.start()
                threads.append(t)

            _size, per_timeout = source_cfg(source)
            deadline = time.time() + per_timeout
            cursors = [0] * len(buckets)
            count = 0
            while True:
                drained = _drain(buckets, cursors, source, seen_identifiers, seen_lock, emit)
                count += drained
                alive = any(t.is_alive() for t in threads)
                if not alive or time.time() > deadline:
                    break
                time.sleep(0.12)
            # final flush of anything that landed at the very end
            count += _drain(buckets, cursors, source, seen_identifiers, seen_lock, emit)
            timed_out = any(t.is_alive() for t in threads)
            emit('source_done', {'source': source, 'count': count, 'timed_out': timed_out})
        except Exception as err:
            emit('source_error', {'source': source, 'message': str(err)})
        finally:
            with seen_lock:
                active['n'] -= 1
                if active['n'] == 0:
                    out.put(None)  # sentinel: all sources finished

    valid = [s for s in SOURCE_ORDER if s in sources]
    if not valid:
        yield 'event: done\ndata: {"count": 0}\n\n'
        return

    active['n'] = len(valid)
    for source in valid:
        emit('source_start', {'source': source,
                              'label': SUPPORTED_SOURCES[source]['label']})
        threading.Thread(target=run_source, args=(source,), daemon=True).start()

    total = 0
    while True:
        msg = out.get()
        if msg is None:
            break
        if msg.startswith('event: result'):
            total += 1
        yield msg
    yield f'event: done\ndata: {{"count": {total}}}\n\n'


def _safe_search(client, keyword, url, bucket, progress):
    # musicdl 不同版本 _search 的签名不一致（2.14 起去掉了 progress_id），
    # 这里先按新签名调用，TypeError 时回退到旧签名。
    try:
        return client._search(keyword=keyword, search_url=url, request_overrides={},
                              song_infos=bucket, progress=progress, progress_id=0)
    except TypeError:
        pass
    except Exception:
        return None
    try:
        return client._search(keyword=keyword, search_url=url, request_overrides={},
                              song_infos=bucket, progress=progress)
    except Exception:
        return None


def _drain(buckets, cursors, source, seen, lock, emit):
    '''Emit every newly-appeared track across all page buckets; dedup by id.'''
    emitted = 0
    for i, bucket in enumerate(buckets):
        while cursors[i] < len(bucket):
            song_info = bucket[cursors[i]]
            cursors[i] += 1
            try:
                ident = str(getattr(song_info, 'identifier', None))
                with lock:
                    if ident in seen:
                        continue
                    seen.add(ident)
                token = REGISTRY.add(song_info, source)
                emit('result', _track_payload(song_info, token))
                emitted += 1
            except Exception:
                continue
    return emitted


# ---------------------------------------------------------------------------
# home recommendations: own recommendation pool + background prewarm cache
# ---------------------------------------------------------------------------
HOME_SINGERS = [
    ('周杰伦', '青春必听'), ('林俊杰', '行走的CD'), ('邓紫棋', '高音女王'),
    ('陈奕迅', '粤语情歌'), ('周深', '空灵嗓音'), ('毛不易', '平凡叙事'),
    ('薛之谦', '伤感情歌'), ('五月天', '热血摇滚'), ('张学友', '歌神经典'),
    ('李荣浩', '一人乐队'), ('许嵩', '青春记忆'), ('汪苏泷', '甜歌小王子'),
    ('王菲', '华语天后'), ('孙燕姿', '治愈女声'), ('朴树', '民谣诗人'),
    ('赵雷', '民谣歌手'), ('beyond', '摇滚传奇'), ('刘若英', '温暖陪伴'),
    ('梁静茹', '情歌天后'), ('告五人', '独立乐队'), ('单依纯', '新生代女声'),
    ('张杰', '实力男声'), ('陶喆', 'R&B教父'), ('王力宏', '全能创作'),
    ('林宥嘉', '迷幻情歌'), ('李宗盛', '人生百味'),
    ('古巨基', '粤语情歌'), ('张国荣', '永远的哥哥'), ('梅艳芳', '百变天后'),
    ('罗大佑', '华语教父'), ('齐秦', '狼的时代'), ('张信哲', '情歌王子'),
    ('任贤齐', '对面的女孩'), ('周传雄', '黄昏记忆'), ('张韶涵', '励志女声'),
    ('蔡依林', '舞曲天后'), ('S.H.E', '少女时代'), ('飞儿乐团', '华语乐队'),
    ('苏打绿', '文艺摇滚'), ('南拳妈妈', '校园情歌'), ('杨宗纬', '催泪男声'),
    ('萧敬腾', '摇滚唱将'), ('田馥甄', '文艺女声'), ('莫文蔚', '性感低音'),
    ('那英', '大姐大'), ('韩红', '天亮了'), ('老狼', '校园民谣'),
    ('痛仰乐队', '公路摇滚'), ('万能青年旅店', '山海'), ('逃跑计划', '夜空中最亮的星'),
    ('陈粒', '民谣女声'), ('房东的猫', '轻民谣'), ('李健', '音乐诗人'),
    ('谭咏麟', '粤语金曲'), ('陈慧琳', '粤语流行'), ('容祖儿', '粤语女声'),
    ('卫兰', '粤语甜嗓'), ('Twins', '青春粤语'), ('许廷铿', '新生代粤语'),
    ('方大同', '灵魂R&B'), ('胡彦斌', '国风R&B'), ('汪峰', '摇滚力量'),
    ('许巍', '蓝莲花'), ('伍佰', '台语摇滚'), ('动力火车', '高亢对唱'),
    ('信乐团', '死了都要爱'), ('孙楠', '实力高音'), ('刘惜君', '治愈女声'),
    # ---- 2.0.2 扩容：歌手歌单「换一批」要能换出没见过的人 ----
    ('李宇春', '舞台女王'), ('张靓颖', '海豚音'), ('张碧晨', '影视OST'),
    ('郁可唯', '治愈女声'), ('于文文', '体面'), ('徐佳莹', '创作女声'),
    ('艾怡良', '灵魂嗓音'), ('蔡健雅', '都会女声'), ('戴佩妮', '创作才女'),
    ('陈雪凝', '网络情歌'), ('郭顶', '飞行器'), ('郭静', '甜美女声'),
    ('卢广仲', '台式民谣'), ('韦礼安', '创作歌手'), ('张震岳', '台湾摇滚'),
    ('梁咏琪', '粤语甜心'), ('郑秀文', '港乐天后'), ('陈慧娴', '千千阙歌'),
    ('叶倩文', '潇洒走一回'), ('林忆莲', '都市情歌'), ('王杰', '沧桑浪子'),
    ('林子祥', '男儿当自强'), ('谭维维', '摇滚女声'), ('苏运莹', '野子'),
    ('阿肆', '独立女声'), ('好妹妹乐队', '民谣组合'), ('声音玩具', '独立摇滚'),
    ('新裤子', '复古摇滚'), ('刺猬乐队', '独立摇滚'), ('草东没有派对', '台北摇滚'),
    ('落日飞车', '浪漫摇滚'), ('陈鸿宇', '民谣诗人'), ('马頔', '南山南'),
    ('宋冬野', '董小姐'), ('李志', '民谣现场'), ('赵照', '当你老了'),
    ('程璧', '诗歌民谣'), ('莫西子诗', '民谣原声'), ('谢春花', '民谣女声'),
    ('隔壁老樊', '沙哑情歌'), ('沈以诚', '治愈男声'), ('周兴哲', '台式情歌'),
    ('蔡琴', '低音天后'), ('徐小凤', '金曲歌后'), ('潘越云', '经典女声'),
    ('辛晓琪', '味道'), ('万芳', '新不了情'), ('顺子', '回家'),
    ('周华健', '朋友'), ('张宇', '用心良苦'), ('游鸿明', '下沙'),
    ('许美静', '城里的月光'), ('黄品源', '小薇'), ('杜德伟', '粤语舞曲'),
    ('庾澄庆', '音乐顽童'), ('童安格', '经典情歌'), ('姜育恒', '再回首'),
]

# 外文/外语曲目：只做少量点缀（目标占推荐总量 5~10%），不含纯人声翻唱标签
HOME_FOREIGN = [
    ('Taylor Swift', '欧美流行'), ('Ed Sheeran', '民谣流行'), ('Coldplay', '英伦摇滚'),
    ('Adele', '灵魂女声'), ('Bruno Mars', '复古放克'), ('The Weeknd', '暗夜R&B'),
    ('Billie Eilish', '暗黑人声'), ('Imagine Dragons', '燃系摇滚'), ('Maroon 5', '流行乐队'),
    ('Linkin Park', '新金属'), ('Michael Jackson', '流行之王'), ('Queen', '传奇摇滚'),
    ('Celine Dion', '天籁高音'), ('Backstreet Boys', '青春和声'), ('Westlife', '情歌男团'),
    ('中島みゆき', '昭和歌姬'), ('米津玄師', '日系创作'), ('YOASOBI', '日系电子'),
    ('宇多田ヒカル', 'J-pop天后'), ('IU', '韩系甜嗓'), ('BIGBANG', 'K-pop经典'),
]
HOME_FOREIGN_RATIO = 12          # 每 12 个推荐席位放 1 位外文歌手（供给略高于 8%，够用不会断）

# 判断一首歌是不是外文（拉丁字母/日文假名/韩文谚文），用于限制同批出现数量
_FOREIGN_RE = re.compile(r'[A-Za-z]{3,}|[\u3040-\u30ff]|[\uac00-\ud7af]')


def _is_foreign(t):
    try:
        text = '%s %s' % (t.get('song_name') or t.get('song') or '', t.get('singers') or '')
    except Exception:
        return False
    if _FOREIGN_RE.search(text):
        return True
    s = str(t.get('singers') or '')
    return any(n and n[0] in s for n in HOME_FOREIGN)   # 日文汉字名（如米津玄師）靠名单兜底


def _spread(items, n, per=2):
    '''同一歌手最多占 per 个席位，避免首页被一两位歌手刷屏。'''
    out, cnt = [], {}
    for t in items:
        s = str(t.get('singers') or '').strip()
        if cnt.get(s, 0) >= per:
            continue
        cnt[s] = cnt.get(s, 0) + 1
        out.append(t)
        if len(out) >= n:
            break
    return out


def _mix_foreign(items, n, quota):
    '''从 items 里取 n 首，并按 quota 定量放外文（约 1/12 席位），位置随机。
    这样外文占比稳定、也不会一次刷出一串外文歌。'''
    foreign = _spread([t for t in items if _is_foreign(t)], n)
    local = _spread([t for t in items if not _is_foreign(t)], n)
    take = max(0, min(int(quota), len(foreign), max(0, n - 1)))
    out = list(local[:n - take])
    for t in random.sample(foreign, take):
        out.insert(random.randint(0, len(out)), t)
    if take == 0:                         # 只看华语：宁缺不补外文
        return out[:n]
    if len(out) < n:                      # 华语不够就用外文补，别让首页空着
        for t in foreign:
            if len(out) >= n:
                break
            if t not in out:
                out.append(t)
    return out[:n]

# 首页预热只用响应快的源；每轮再轮一个慢源，增加来源多样性
PREWARM_SOURCES = ['MiguMusicClient', 'KuwoMusicClient']
SLOW_SOURCES = ['QQMusicClient', 'NeteaseMusicClient', 'QianqianMusicClient']
# 2.0.5：首屏不再等最慢的源。凑够 PREWARM_TARGET 首、或者到 PREWARM_DEADLINE 秒就收工；
# 池子里已经有货时，一轮至少再补 PREWARM_FLOOR 首。
PREWARM_TARGET = 12
PREWARM_FLOOR = 6
PREWARM_DEADLINE = 15
FAST_TMO = 20            # 快源（咪咕/酷我）实测 10 秒左右，留一倍余量
SLOW_TMO = 15            # 慢源（QQ/网易/千千）原来 55 秒，纯浪费时间，砍到 15

# 2.0.6：首页推荐只要「能听的正式版本」。伴奏、纯音乐这类一律不进推荐池，
# 但搜索接口不拦——想听伴奏去搜索照样能搜到。
# 注意 has_lyric 对伴奏版本也返回 True，所以只能靠标题关键词判断。
REC_BLOCK = ('伴奏', '纯音乐', '纯享', '钢琴版', '钢琴曲', '演奏版', '轻音乐',
             '无人声', '消音', 'instrumental', 'karaoke', 'off vocal', 'backing track')
PREWARM_WANT = 2         # 2.0.6：每位歌手只取 2 首（首页同一歌手最多 2 席），搜得更快
HOME_CACHE = {'tracks': [], 'stamp': 0, 'warming': False, 'keys': set(), 'used': set(),
              'used_f': set()}
HOME_LOCK = threading.Lock()
HOME_ACTIVE = False        # 前端是否正在播放；暂停后不再补货
HOME_CAP = 150


def _song_key(song_name, singers):
    '''归一化去重键：去掉括号里的版本信息（中英文括号都算）和空白。'''
    text = '%s|%s' % (song_name or '', singers or '')
    text = re.sub(r'[（(【\[].*?[）)】\]]', '', text)
    text = re.sub(r'[\s\-_·、,，&]', '', text).lower()
    return text


def search_once(keyword, source, want=5, timeout=30):
    '''同步版搜索：跑一次 _search，收集已解析出地址的曲目（带超时）。'''
    try:
        client = MANAGER.client(source)
        search_urls = client._constructsearchurls(keyword=keyword, rule={}, request_overrides={})
    except Exception:
        return []
    progress = _NullProgress()
    buckets = [[] for _ in search_urls]
    threads = []
    for i, url in enumerate(search_urls):
        t = threading.Thread(target=_safe_search,
                             args=(client, keyword, url, buckets[i], progress), daemon=True)
        t.start()
        threads.append(t)

    cursors = [0] * len(buckets)
    out, seen = [], set()
    deadline = time.time() + timeout
    while time.time() < deadline:
        for i, bucket in enumerate(buckets):
            while cursors[i] < len(bucket):
                si = bucket[cursors[i]]
                cursors[i] += 1
                ident = str(getattr(si, 'identifier', id(si)))
                if ident in seen:
                    continue
                seen.add(ident)
                url = getattr(si, 'download_url', None)
                if isinstance(url, str) and url.startswith('http'):
                    out.append(si)
        if len(out) >= want:
            break
        if not any(t.is_alive() for t in threads):
            break
        time.sleep(0.15)
    return out[:want]


def _rec_blocked(si):
    '''2.0.6：判断这首歌该不该进首页推荐。带「伴奏 / 纯音乐」等字样的直接挡掉。'''
    name = str(getattr(si, 'song_name', '') or '').lower()
    for kw in REC_BLOCK:
        if kw in name:
            return True
    return False


def _commit_tracks(items):
    '''2.0.5：拿到就写进推荐池，不再等整轮跑完。
    谁先回来谁先上屏，慢源晚到只当后台补货。调用方不要持 HOME_LOCK（内部自己加锁）。'''
    added = 0
    with HOME_LOCK:
        for si, src in items:
            try:
                if _rec_blocked(si):        # 2.0.6：伴奏 / 纯音乐不进推荐
                    continue
                key = _song_key(str(si.song_name), str(si.singers))
                if key in HOME_CACHE['keys']:
                    continue
                HOME_CACHE['keys'].add(key)
                token = REGISTRY.add(si, src)
                HOME_CACHE['tracks'].append(_track_payload(si, token))
                added += 1
            except Exception:
                continue
        # 缓存过长时只丢最早的曲目（token 过期也不影响已播的）
        if len(HOME_CACHE['tracks']) > HOME_CAP:
            HOME_CACHE['tracks'] = HOME_CACHE['tracks'][-HOME_CAP:]
        if added:
            HOME_CACHE['stamp'] = time.time()
    return added


def prewarm_home(singers=3):
    '''后台挑几个歌手跑一遍搜索，把结果塞进首页缓存。按牌堆顺序取歌手，尽量不重复。
    2.0.5：结果边到边写，凑够 PREWARM_TARGET 或到 PREWARM_DEADLINE 就收工，
    慢源再也拖不住首屏。'''
    with HOME_LOCK:
        if HOME_CACHE['warming']:
            return
        HOME_CACHE['warming'] = True
        start_len = len(HOME_CACHE['tracks'])
    need = max(PREWARM_FLOOR, PREWARM_TARGET - start_len)
    enough = threading.Event()
    try:
        with HOME_LOCK:
            used = HOME_CACHE['used']
            pool = [s for s in HOME_SINGERS if s[0] not in used]
            if len(pool) < singers:          # 一轮歌手都搜完了，从头再来
                used.clear()
                pool = list(HOME_SINGERS)
        random.shuffle(pool)
        picked = pool[:singers]
        # 每 HOME_FOREIGN_RATIO 个推荐席位混 1 位外文歌手，占比稳定在 8% 左右
        with HOME_LOCK:
            tick = HOME_CACHE.get('f_tick', 0)
            HOME_CACHE['f_tick'] = tick + singers
            used_f = HOME_CACHE.setdefault('used_f', set())
        if singers >= 2 and (tick == 0 or (tick // HOME_FOREIGN_RATIO) != ((tick + singers) // HOME_FOREIGN_RATIO)):
            fpool = [s for s in HOME_FOREIGN if s[0] not in used_f]
            if not fpool:
                with HOME_LOCK:
                    used_f.clear()
                fpool = list(HOME_FOREIGN)
            if fpool:
                pick_f = random.choice(fpool)
                picked = picked[:singers - 1] + [pick_f]
                with HOME_LOCK:
                    HOME_CACHE.setdefault('used_f', set()).add(pick_f[0])
        with HOME_LOCK:
            for name, _desc in picked:
                HOME_CACHE['used'].add(name)
        def work(name, src, tmo=20):
            got = search_once(name, src, want=PREWARM_WANT, timeout=tmo)
            if not got:
                return
            # 2.0.5：拿到就写池子，谁先回来谁先上屏
            if _commit_tracks([(g, src) for g in got]):
                with HOME_LOCK:
                    got_now = len(HOME_CACHE['tracks']) - start_len
                if got_now >= need:
                    enough.set()          # 够了，别等剩下那个慢的

        # 每轮留一个位置给「慢源」，让首页推荐不只来自咪咕/酷我
        with HOME_LOCK:
            slow_idx = HOME_CACHE.get('round', 0) % len(SLOW_SOURCES)
            HOME_CACHE['round'] = HOME_CACHE.get('round', 0) + 1
        plan = []
        for i, (name, _desc) in enumerate(picked):
            if i == 2:
                plan.append((name, SLOW_SOURCES[slow_idx], SLOW_TMO))   # 2.0.5：55 秒 → 15 秒
            else:
                plan.append((name, PREWARM_SOURCES[i % len(PREWARM_SOURCES)], FAST_TMO))

        threads = []
        for name, src, tmo in plan:
            t = threading.Thread(target=work, args=(name, src, tmo), daemon=True)
            t.start()
            threads.append(t)
        # 2.0.5：只等到「够数」或「到点」，不再死等每一个线程
        deadline = time.time() + PREWARM_DEADLINE
        while time.time() < deadline and not enough.is_set():
            if not any(t.is_alive() for t in threads):
                break
            time.sleep(0.1)
        # 到点还没回来的线程继续在后台跑，结果回来照样补进池子（不影响已经上屏的）
    finally:
        with HOME_LOCK:
            HOME_CACHE['warming'] = False


# ---------------------------------------------------------------------------
# downloads: chunked, with live progress, using the musicdl-resolved URL
# ---------------------------------------------------------------------------
DOWNLOADS = {}
DL_LOCK = threading.Lock()


def _safe_name(name):
    name = re.sub(r'[\\/:*?"<>|]', '_', name or 'track').strip()
    return name[:120] or 'track'


def run_download(download_id, token):
    entry = REGISTRY.get(token)
    if not entry:
        _set_dl(download_id, status='error', message='曲目已过期，请重新搜索')
        return
    song = entry['song_info']
    url = getattr(song, 'download_url', None)
    if not isinstance(url, str) or not url.startswith('http'):
        _set_dl(download_id, status='error', message='该曲目没有可用的下载地址')
        return

    source = entry['source']
    sub = os.path.join(DOWNLOAD_DIR, SUPPORTED_SOURCES.get(source, {}).get('short', source))
    os.makedirs(sub, exist_ok=True)
    ext = (str(song.ext) or 'mp3').lstrip('.')
    fname = f"{_safe_name(str(song.song_name))} - {_safe_name(str(song.singers))}.{ext}"
    path = os.path.join(sub, fname)

    try:
        with requests.get(url, headers=entry['headers'], cookies=entry['cookies'],
                          stream=True, timeout=(10, 30), verify=False) as resp:
            resp.raise_for_status()
            total = int(float(resp.headers.get('Content-Length', 0) or 0))
            if total <= 0:
                total = int(getattr(song, 'file_size_bytes', 0) or 0)
            _set_dl(download_id, status='downloading', total=total, downloaded=0,
                    name=fname, path=path)
            done = 0
            last = time.time()
            last_bytes = 0
            tmp = path + '.part'
            with open(tmp, 'wb') as fp:
                for chunk in resp.iter_content(chunk_size=256 * 1024):
                    if not chunk:
                        continue
                    fp.write(chunk)
                    done += len(chunk)
                    now = time.time()
                    if now - last >= 0.25:
                        speed = (done - last_bytes) / (now - last)
                        _set_dl(download_id, downloaded=done, total=total, speed=speed)
                        last, last_bytes = now, done
            os.replace(tmp, path)
            _set_dl(download_id, status='done', downloaded=done,
                    total=total or done, speed=0, name=fname, path=path)
    except Exception as err:
        _set_dl(download_id, status='error', message=str(err))


def _set_dl(download_id, **fields):
    with DL_LOCK:
        rec = DOWNLOADS.setdefault(download_id, {})
        rec.update(fields)
        rec['updated'] = time.time()


def _get_dl(download_id):
    with DL_LOCK:
        return dict(DOWNLOADS.get(download_id, {}))


# ---------------------------------------------------------------------------
# Flask app + routes
# ---------------------------------------------------------------------------
app = Flask(__name__, static_folder=None)
requests.packages.urllib3.disable_warnings()


@app.route('/')
def index():
    return send_from_directory(STATIC_DIR, 'index.html')


@app.route('/static/<path:fname>')
def static_files(fname):
    return send_from_directory(STATIC_DIR, fname)


@app.route('/api/sources')
def api_sources():
    return jsonify([
        {'id': sid, 'label': SUPPORTED_SOURCES[sid]['label'],
         'short': SUPPORTED_SOURCES[sid]['short'], 'default': SUPPORTED_SOURCES[sid]['default']}
        for sid in SOURCE_ORDER
    ])


def _boost_fav(picks, pool, favs):
    '''首页给「关注的歌手」配到约 33% 的席位（12 首里 4 首）。
    不够就按池子里有的补，绝不覆盖那唯一一首外文。'''
    if not favs or not picks:
        return picks
    n = len(picks)

    def _hit(t):
        s = str(t.get('singers') or '')
        return any(f and f in s for f in favs)

    target = max(1, min(int(n * 0.4), int(round(n * 0.35))))
    out = list(picks)
    have = sum(1 for t in out if _hit(t))
    need = target - have
    if need <= 0:
        return out

    foreign_idx = [i for i, t in enumerate(out) if _is_foreign(t)]
    protect = set(foreign_idx) if len(foreign_idx) == 1 else set()

    seen = set(t.get('token') for t in out)
    cands = []
    for t in pool:
        if len(cands) >= need:
            break
        if t.get('token') in seen or not _hit(t):
            continue

        cands.append(t)
        seen.add(t.get('token'))

    slots = [i for i, t in enumerate(out) if not _hit(t) and i not in protect]
    need = min(need, len(cands), len(slots))
    if need <= 0:
        return out
    # 均匀铺开，别让关注的歌挤成一排
    step = len(slots) / float(need)
    picked = []
    for k in range(need):
        lo = int(round(k * step))
        hi = max(lo, int(round((k + 1) * step)) - 1)
        hi = min(hi, len(slots) - 1)
        picked.append(slots[random.randint(lo, hi)])
    for t, idx in zip(cands, sorted(set(picked))):
        out[idx] = t
    return out

@app.route('/api/home')
def api_home():
    '''首页推荐：不搜索也有歌可放。foreign=0 时只出华语（v1.6 口味开关）。'''
    want_foreign = (request.args.get('foreign', '1') != '0')
    with HOME_LOCK:
        cached = list(HOME_CACHE['tracks'])
        warming = HOME_CACHE['warming']
    random.shuffle(cached)
    favs = [x.strip() for x in (request.args.get('fav') or '').split(',') if x.strip()][:8]
    daily = _mix_foreign(cached, 12, 1 if want_foreign else 0)   # 12 首里 1 首外文 ≈ 8%
    daily = _boost_fav(daily, cached, favs)
    if len(daily) < 6 and not warming:
        threading.Thread(target=prewarm_home, kwargs={'singers': 3}, daemon=True).start()
        warming = True
    # 2.0.4：歌手歌单不再随首页接口下发，交给 /api/playlists 单独管，
    # 否则点「换一批推荐」会把歌手歌单一并刷掉。
    return jsonify({'daily': daily,
                    'warming': bool(warming), 'cached': len(cached)})


_SINGER_DESC = {x[0]: x[1] for x in HOME_SINGERS}
_FOREIGN_NAMES = set(x[0] for x in HOME_FOREIGN)


def _pl_pick(n, want_foreign, current=None, keep_ratio=0.45):
    '''2.0.2 歌手歌单选人（2.0.2 修订版）：
    以「屏幕上这批」为基准，保留约 45% 的老面孔，其余随机换新。
    current 传当前这批歌手名（逗号分隔），不传就是全新一批。'''
    cur_names = [x.strip() for x in (current or []) if x and x.strip()][:n]
    cur = [x for x in cur_names if x in _SINGER_DESC]   # 外文不在 HOME_SINGERS 里，只保留中文池内的
    if cur:
        # 10 位时 4~5 个保留，平均 45%
        keep_n = int(round(len(cur) * keep_ratio))
        keep_n = max(0, min(len(cur), keep_n + (1 if random.random() < 0.5 else 0)))
        keep = random.sample(cur, keep_n)
    else:
        keep = []
    taken = set(cur_names) | set(keep)   # 整批都排除（含外文位），重复的就只有刻意保留那几个
    pool = [x for x in HOME_SINGERS if x[0] not in taken]
    rest = random.sample(pool, min(n - len(keep), len(pool)))
    picks = [(k, _SINGER_DESC[k]) for k in keep] + rest
    # 含外文模式：这 10 位里没有外文就换掉一位（优先换非保留的，且尽量不撞当前这批）
    if want_foreign and n >= 6 and not any(t in _FOREIGN_NAMES for t, _ in picks):
        idxs = [i for i, (t, _) in enumerate(picks) if t not in keep] or list(range(len(picks)))
        if idxs:
            fpool = [x for x in HOME_FOREIGN if x[0] not in taken] or list(HOME_FOREIGN)
            t, d = random.choice(fpool)
            picks[random.choice(idxs)] = (t, d)
    random.shuffle(picks)
    return picks


@app.route('/api/playlists')
def api_playlists():
    '''2.0.2「歌手歌单 · 换一批」：和当前这批比，重复率约 45%。
    current 传现在屏幕上的歌手名（逗号分隔）；不带就是全新的 10 位。'''
    want_foreign = (request.args.get('foreign', '1') != '0')
    current = [x.strip() for x in (request.args.get('current') or '').split(',') if x.strip()]
    try:
        n = min(12, max(3, int(request.args.get('n') or 10)))
    except Exception:
        n = 10
    picks = _pl_pick(n, want_foreign, current)
    playlists = [{'kw': t, 'title': t, 'desc': d} for t, d in picks]
    repeat = len([t for t, _ in picks if t in current])
    return jsonify({'playlists': playlists, 'repeat': repeat, 'n': len(picks),
                    'pool': len(HOME_SINGERS)})


@app.route('/api/more')
def api_more():
    '''续播/实时更新用：返回缓存里还没出现过的推荐（seen 传已展示的 token）。'''
    want_foreign = (request.args.get('foreign', '1') != '0')
    seen = set(filter(None, (request.args.get('seen') or '').split(',')))
    try:
        n = min(12, max(1, int(request.args.get('n') or 6)))
    except Exception:
        n = 6
    with HOME_LOCK:
        cached = list(HOME_CACHE['tracks'])
        warming = HOME_CACHE['warming']
    fresh = [t for t in cached if t.get('token') not in seen]
    random.shuffle(fresh)
    picks = _mix_foreign(fresh, n, (1 if random.random() < n / 12.0 else 0) if want_foreign else 0)
    if len(picks) < n:
        if not warming:
            threading.Thread(target=prewarm_home, kwargs={'singers': 4}, daemon=True).start()
            warming = True
        # 等一小会儿预热结果，能补上就直接给，补不上再让前端重试
        deadline = time.time() + 3
        while len(picks) < n and time.time() < deadline:
            time.sleep(0.5)
            with HOME_LOCK:
                cached = list(HOME_CACHE['tracks'])
                warming = HOME_CACHE['warming']
            fresh = [t for t in cached if t.get('token') not in seen]
            random.shuffle(fresh)
            picks = _mix_foreign(fresh, n, (1 if want_foreign and random.random() < n / 12.0 else 0))
    return jsonify({'tracks': picks, 'warming': bool(warming),
                    'cached': len(cached), 'idle': len(fresh) <= len(picks)})


@app.route('/api/active')
def api_active():
    '''前端播放/暂停时打个招呼：暂停后后台就不再补推荐。'''
    global HOME_ACTIVE
    HOME_ACTIVE = (request.args.get('on') or '0') != '0'
    return jsonify({'active': HOME_ACTIVE})


@app.route('/api/search')
def api_search():
    keyword = (request.args.get('q') or '').strip()
    raw_sources = (request.args.get('sources') or '').strip()
    sources = [s for s in raw_sources.split(',') if s in SUPPORTED_SOURCES]
    if not sources:
        sources = [s for s in SOURCE_ORDER if SUPPORTED_SOURCES[s]['default']]
    if not keyword:
        return jsonify({'error': '请输入搜索关键词'}), 400

    @stream_with_context
    def generate():
        yield 'retry: 10000\n\n'
        for msg in search_stream(keyword, sources):
            yield msg

    return Response(generate(), mimetype='text/event-stream',
                    headers={'Cache-Control': 'no-cache', 'X-Accel-Buffering': 'no'})


@app.route('/api/resolve')
def api_resolve():
    '''v2.0.0 「我喜欢」用：拿歌名/歌手/时长重新解析出一条可播地址。
    收藏只存元信息，不存会过期的直链，所以播放前必须按需重查。'''
    title = (request.args.get('title') or '').strip()
    artist = (request.args.get('artist') or '').strip()
    dur = (request.args.get('dur') or '').strip()
    prefer = (request.args.get('source') or '').strip()

    raw_sources = (request.args.get('sources') or '').strip()
    sources = [s for s in raw_sources.split(',') if s in SUPPORTED_SOURCES]
    if not sources:
        sources = [s for s in SOURCE_ORDER if SUPPORTED_SOURCES[s]['default']]
    if not title:
        return jsonify({'error': '缺少歌名', 'tracks': []}), 400

    # 收藏时记的源（短名）优先，命中就早停，省时间
    if prefer:
        for sid in list(sources):
            if SUPPORTED_SOURCES[sid]['short'] == prefer:
                sources.remove(sid)
                sources.insert(0, sid)
                break

    keyword = ('%s %s' % (title, artist)).strip()

    def want_seconds(text):
        parts = str(text or '').split(':')
        try:
            if len(parts) == 2:
                return int(parts[0]) * 60 + int(parts[1])
            if len(parts) == 3:
                return int(parts[0]) * 3600 + int(parts[1]) * 60 + int(parts[2])
        except Exception:
            pass
        return None

    def seconds_of(si):
        d = getattr(si, 'duration', None)
        if isinstance(d, (int, float)):
            return int(d)
        return want_seconds(d)

    def _n(v):
        v = re.sub(r'[（(【\[].*?[）)】\]]', '', v or '')
        return re.sub(r'[\s\-_·、,，&]', '', v).lower()

    target = want_seconds(dur)
    norm_title = _n(title)

    def score(si):
        s = 0
        if _n(getattr(si, 'song_name', '')) == norm_title:
            s += 6
        elif norm_title and norm_title in _n(getattr(si, 'song_name', '')):
            s += 2
        if artist and _n(artist) in _n(getattr(si, 'singers', '')):
            s += 4
        secs = seconds_of(si)
        if target and secs:
            diff = abs(secs - target)
            if diff <= 2:
                s += 5
            elif diff <= 8:
                s += 2
            elif diff > 40:
                s -= 4
        return s

    best = None
    best_score = -99
    for sid in sources:
        try:
            hits = search_once(keyword, sid, want=6, timeout=18)
        except Exception:
            hits = []
        for si in hits:
            sc = score(si)
            if sc > best_score:
                best_score, best = sc, (si, sid)
        if best is not None and best_score >= 9:
            break

    if best is None or best_score < 0:
        return jsonify({'tracks': [], 'error': '没搜到这首歌'})

    si, sid = best
    token = REGISTRY.add(si, sid)
    return jsonify({'tracks': [_track_payload(si, token)], 'score': best_score})


@app.route('/api/stream/<token>')
def api_stream(token):
    '''Proxy the upstream audio with Range support so <audio> can seek.'''
    entry = REGISTRY.get(token)
    if not entry:
        return 'expired', 404
    song = entry['song_info']
    url = getattr(song, 'download_url', None)
    if not isinstance(url, str) or not url.startswith('http'):
        return 'no audio url', 404

    upstream_headers = dict(entry['headers'])
    range_header = request.headers.get('Range')
    if range_header:
        upstream_headers['Range'] = range_header

    try:
        up = requests.get(url, headers=upstream_headers, cookies=entry['cookies'],
                          stream=True, timeout=(10, 30), verify=False)
    except Exception as err:
        return f'upstream error: {err}', 502

    ext = (str(song.ext) or 'mp3').lstrip('.').lower()
    resp_headers = {
        'Content-Type': RESULT_EXT_TO_MIME.get(ext, 'application/octet-stream'),
        'Accept-Ranges': 'bytes',
        'Cache-Control': 'no-cache',
    }
    for h in ('Content-Length', 'Content-Range'):
        if h in up.headers:
            resp_headers[h] = up.headers[h]

    def generate():
        try:
            for chunk in up.iter_content(chunk_size=64 * 1024):
                if chunk:
                    yield chunk
        finally:
            up.close()

    return Response(stream_with_context(generate()), status=up.status_code,
                    headers=resp_headers)


COVER_CACHE = {}
COVER_LOCK = threading.Lock()

@app.route('/api/cover/<token>')
def api_cover(token):
    '''Proxy cover art (some hosts block hotlinking / need referer).'''
    entry = REGISTRY.get(token)
    if not entry:
        return '', 404
    url = getattr(entry['song_info'], 'cover_url', None)
    if not isinstance(url, str) or not url.startswith('http'):
        return '', 404
    with COVER_LOCK:
        hit = COVER_CACHE.get(url)
    if hit:
        return Response(hit[0], status=200,
                        headers={'Content-Type': hit[1], 'Cache-Control': 'public, max-age=86400'})
    try:
        up = requests.get(url, headers={'User-Agent': entry['headers'].get('User-Agent', 'Mozilla/5.0')},
                          timeout=(4, 6), verify=False)
        ct = up.headers.get('Content-Type', 'image/jpeg')
        if up.status_code == 200:
            with COVER_LOCK:
                if len(COVER_CACHE) > 300:
                    COVER_CACHE.clear()
                COVER_CACHE[url] = (up.content, ct)
        return Response(up.content, status=up.status_code,
                        headers={'Content-Type': ct, 'Cache-Control': 'public, max-age=86400'})
    except Exception:
        return '', 502


@app.route('/api/lyric/<token>')
def api_lyric(token):
    entry = REGISTRY.get(token)
    if not entry:
        return jsonify({'lyric': ''})
    return jsonify({'lyric': getattr(entry['song_info'], 'lyric', '') or ''})


@app.route('/api/download', methods=['POST'])
def api_download():
    data = request.get_json(force=True, silent=True) or {}
    token = data.get('token')
    entry = REGISTRY.get(token)
    if not entry:
        return jsonify({'error': '曲目已过期，请重新搜索'}), 404
    download_id = uuid.uuid4().hex[:16]
    _set_dl(download_id, status='starting', downloaded=0, total=0,
            name=str(entry['song_info'].song_name))
    threading.Thread(target=run_download, args=(download_id, token), daemon=True).start()
    return jsonify({'download_id': download_id})


@app.route('/api/download/<download_id>/progress')
def api_download_progress(download_id):
    @stream_with_context
    def generate():
        yield 'retry: 10000\n\n'
        while True:
            rec = _get_dl(download_id)
            if not rec:
                yield 'event: error\ndata: {"message":"unknown download"}\n\n'
                return
            yield f'event: progress\ndata: {json.dumps(rec, ensure_ascii=False)}\n\n'
            if rec.get('status') in ('done', 'error'):
                return
            time.sleep(0.3)

    return Response(generate(), mimetype='text/event-stream',
                    headers={'Cache-Control': 'no-cache', 'X-Accel-Buffering': 'no'})


@app.route('/api/file/<download_id>')
def api_file(download_id):
    rec = _get_dl(download_id)
    if not rec or rec.get('status') != 'done' or not rec.get('path'):
        return 'not ready', 404
    path = rec['path']
    return send_from_directory(os.path.dirname(path), os.path.basename(path), as_attachment=True)


def _start_home_worker():
    '''启动首页推荐的后台预热与保活（桌面版与命令行都走这里）。'''
    if os.environ.get('SOUNDTRACK_NO_PREWARM') == '1':
        return
    if globals().get('_HOME_WORKER_STARTED'):
        return
    globals()['_HOME_WORKER_STARTED'] = True

    def _boot_warm():
        # 2.0.5：两轮就够。一轮 15 秒内能凑十几首，原来硬跑四轮只是在给自己加等待
        # 2.0.5：首轮挑 6 位歌手。首页同一位歌手最多占 2 个席位，
        # 4 位最多只能铺 8 张卡，永远凑不满 12 张，必须从人头上补。
        for _i in range(2):
            try:
                prewarm_home(singers=8 if _i == 0 else 4)
            except Exception:
                pass
            with HOME_LOCK:
                if len(HOME_CACHE['tracks']) >= 24:
                    break

    def _home_keeper():
        '''只在正在播放时补货；暂停就停手（v1.6 播放才更新）。'''
        while True:
            try:
                if not HOME_ACTIVE:
                    time.sleep(15)
                    continue
                with HOME_LOCK:
                    left = len(HOME_CACHE['tracks'])
                    busy = HOME_CACHE['warming']
                if left < 90 and not busy:
                    prewarm_home(singers=4)
            except Exception:
                pass
            time.sleep(60)

    threading.Thread(target=_boot_warm, daemon=True).start()
    threading.Thread(target=_home_keeper, daemon=True).start()


_start_home_worker()


if __name__ == '__main__':
    port = int(os.environ.get('PORT', 5000))
    print(f'\n  🎵  Music player running at  http://127.0.0.1:{port}\n')
    app.run(host='127.0.0.1', port=port, threaded=True, debug=False)
