'use strict';

/* ------------------------------------------------------------------ */
/* state + refs                                                        */
/* ------------------------------------------------------------------ */
const $ = (s) => document.querySelector(s);
const audio = $('#audio');

/* ------------------------------------------------------------------ */
/* 深色 / 浅色主题                                                     */
/* 电脑端：深色、浅色二选一                                             */
/* 安卓端：深色、浅色、跟随系统三选一                                    */
/* ------------------------------------------------------------------ */
const THEME_KEY = 'si_theme';
const IS_ANDROID = /Android/i.test(navigator.userAgent);
const THEME_SVG = {
  dark: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><path d="M20 14.5A8.5 8.5 0 0 1 9.5 4 8.5 8.5 0 1 0 20 14.5z"/></svg>',
  light: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"><circle cx="12" cy="12" r="4.2"/><path d="M12 2.6v2.2M12 19.2v2.2M2.6 12h2.2M19.2 12h2.2M5.3 5.3l1.6 1.6M17.1 17.1l1.6 1.6M18.7 5.3l-1.6 1.6M6.9 17.1l-1.6 1.6"/></svg>',
  system: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9"><circle cx="12" cy="12" r="8.2"/><path d="M12 3.8v16.4a8.2 8.2 0 0 0 0-16.4z" fill="currentColor" stroke="none"/></svg>'
};
let themeMode = (localStorage.getItem(THEME_KEY) || '').trim();
if (!themeMode) themeMode = IS_ANDROID ? 'system' : 'dark';
if (!IS_ANDROID && themeMode === 'system') themeMode = 'dark';   // 电脑端没有跟随系统
function systemPrefersDark() {
  /* v1.8.6：安卓 WebView 的 prefers-color-scheme 跟的是 App 主题而不是系统开关，
     所以优先问原生 Native.systemDark()（读 Configuration.uiMode），拿不到再退回媒体查询 */
  try {
    if (IS_ANDROID && window.Native && window.Native.systemDark) {
      return Number(window.Native.systemDark()) === 1;
    }
  } catch (e) { }
  try { return window.matchMedia('(prefers-color-scheme: dark)').matches; } catch (e) { return true; }
}
function resolvedTheme() {
  if (themeMode === 'system') return systemPrefersDark() ? 'dark' : 'light';
  return themeMode === 'light' ? 'light' : 'dark';
}
function applyTheme() {
  const real = resolvedTheme();
  document.documentElement.setAttribute('data-theme', real);
  document.documentElement.style.colorScheme = real;
  const btn = $('#themeBtn');
  if (btn) btn.innerHTML = THEME_SVG[themeMode] || THEME_SVG.dark;
  document.querySelectorAll('#themeMenu button').forEach(b => {
    b.classList.toggle('on', b.dataset.mode === themeMode);
  });
}
function setTheme(mode) {
  if (mode === 'system' && !IS_ANDROID) mode = 'dark';
  themeMode = mode;
  localStorage.setItem(THEME_KEY, mode);
  applyTheme();
}
applyTheme();
try {
  const mq = window.matchMedia('(prefers-color-scheme: dark)');
  const onChange = () => { if (themeMode === 'system') applyTheme(); };
  if (mq.addEventListener) mq.addEventListener('change', onChange);
  else if (mq.addListener) mq.addListener(onChange);
} catch (e) { }
/* v1.8.6：系统深色开关变化时由原生调用，就地换色，不重载页面、不断歌 */
window.applySystemTheme = function () {
  if (themeMode === 'system') applyTheme();
};

/*
 * v1.6 播放队列模型
 * 每个「曲目」是一个 entry：同一首歌的多个音源折叠在 entry.srcs 里，
 * 播放失败会自动换下一个源，而不是直接跳走。
 *   entry = { id, title, singers, album, duration, cover, srcs:[{token,label,ext,lossless,size}] }
 */
const entries = new Map();      // id -> entry
let queue = [];                 // ordered entry ids
let queueMode = 'search';       // 'home' 推荐续播 / 'search' 搜索 / 'list' 自建列表 / 'fav' 我喜欢
let playOrder = 'order';        // order 顺序 / shuffle 随机 / single 单曲循环
let shuffleDeck = [];
let currentId = null;
let currentAlt = 0;
let refillTries = 0;

let homeOrder = [];             // 首页推荐顺序（entry id）
let homePayload = [];           // 首页推荐原始 payload（续播去重用）
let searchES = null;
let searchRowIds = new Set();   // 本次搜索已经建过行的曲目（判断重复只看本次）
let sources = [];
let lastSearchQuery = '';

/* 推荐口味：含外文 / 只看华语（记住选择） */
let tasteForeign = localStorage.getItem('st_taste') !== '0';

/* ------------------------------------------------------------------ */
/* sources / chips                                                     */
/* ------------------------------------------------------------------ */
async function loadSources() {
  sources = await fetch('/api/sources').then(r => r.json());
  const wrap = $('#chips');
  wrap.innerHTML = '';
  sources.forEach(src => {
    const chip = document.createElement('button');
    chip.type = 'button';
    chip.className = 'chip' + (src.default ? ' on' : '');
    chip.dataset.id = src.id;
    chip.dataset.label = src.label;
    chip.innerHTML = `<span class="dot"></span>${src.label}`;
    chip.onclick = () => {
      chip.classList.toggle('on');
      if (!document.querySelectorAll('.chip.on').length) chip.classList.add('on');
      buildSrcFilter();
    };
    wrap.appendChild(chip);
  });
  buildSrcFilter();
}
function activeSources() {
  return [...document.querySelectorAll('.chip.on')].map(c => c.dataset.id);
}

/* ------------------------------------------------------------------ */
/* 推荐口味切换                                                        */
/* ------------------------------------------------------------------ */
function syncTasteSeg() {
  document.querySelectorAll('#tasteSeg button').forEach(b => {
    b.classList.toggle('on', (b.dataset.foreign === '1') === tasteForeign);
  });
}
document.querySelectorAll('#tasteSeg button').forEach(b => {
  b.onclick = () => {
    const want = b.dataset.foreign === '1';
    if (want === tasteForeign) return;
    tasteForeign = want;
    localStorage.setItem('st_taste', want ? '1' : '0');
    syncTasteSeg();
    homeOrder = [];
    homePayload = [];
    loadHome();
    toast(want ? '推荐已切到：含外文' : '推荐已切到：只看华语');
  };
});
syncTasteSeg();

function foreignParam() {
  return tasteForeign ? '1' : '0';
}

/* ------------------------------------------------------------------ */
/* 通用工具                                                            */
/* ------------------------------------------------------------------ */
const esc = (s) => (s || '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
const ICON_PLAY = `<svg viewBox="0 0 24 24" width="16" height="16"><path d="M8 5v14l11-7z" fill="currentColor"/></svg>`;
const ICON_DL = `<svg viewBox="0 0 24 24" width="16" height="16"><path d="M12 3v10m0 0l-4-4m4 4l4-4M5 19h14" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/></svg>`;
const ICON_QUEUE = `<svg viewBox="0 0 24 24" width="16" height="16"><path d="M4 6h10M4 12h10M4 18h6M18 8v8m0 0l3-3m-3 3l-3-3" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/></svg>`;
const ICON_HEART = `<svg viewBox="0 0 24 24" width="16" height="16"><path d="M12 20s-7-4.6-7-9.3A3.9 3.9 0 0 1 12 8a3.9 3.9 0 0 1 7 2.7C19 15.4 12 20 12 20z" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round"/></svg>`;
const ICON_HEART_ON = `<svg viewBox="0 0 24 24" width="16" height="16"><path d="M12 20s-7-4.6-7-9.3A3.9 3.9 0 0 1 12 8a3.9 3.9 0 0 1 7 2.7C19 15.4 12 20 12 20z" fill="currentColor"/></svg>`;
const ICON_ORDER = `<svg viewBox="0 0 24 24" width="16" height="16"><path d="M4 7h11M4 12h11M4 17h7M19 7v10m0 0l-2.6-2.6M19 17l2.6-2.6" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/></svg>`;
const ICON_SHUFFLE = `<svg viewBox="0 0 24 24" width="16" height="16"><path d="M4 6h3l4 5m3 4l3 3h3M4 18h3l3-3.6M20 6h-3l-3 3.6M17 3l3 3-3 3M17 15l3 3-3 3" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/></svg>`;
const ICON_SINGLE = `<svg viewBox="0 0 24 24" width="16" height="16"><path d="M4 12a8 8 0 1 0 2.4-5.7M4 4.5V8h3.5" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/><text x="12" y="16" font-size="9" font-weight="700" text-anchor="middle" fill="currentColor" font-family="Inter,sans-serif">1</text></svg>`;

function normText(s) {
  return (s || '').toLowerCase()
    .replace(/[（(【\[].*?[）)】\]]/g, '')
    .replace(/[\s\-_·、,，&]/g, '');
}
function verTag(s) {
  const m = (s || '').match(/[（(【\[](.+?)[）)】\]]/);
  return m ? m[1].trim() : '';
}
function parseSize(txt) {
  const m = (txt || '').match(/([\d.]+)\s*([MG])/i);
  if (!m) return 0;
  return parseFloat(m[1]) * (/G/i.test(m[2]) ? 1024 : 1);
}
function srcOf(t) {
  return {
    token: t.token,
    label: t.source || '?',
    ext: t.ext || '',
    lossless: !!t.lossless,
    size: parseSize(t.file_size)
  };
}
function sortSrcs(list) {
  return list.sort((a, b) => (b.lossless - a.lossless) || (b.size - a.size));
}

/* ------------------------------------------------------------------ */
/* 首页 / 推荐                                                         */
/* ------------------------------------------------------------------ */
let homeBusy = false;
let homeAttempt = 0;
let homePending = false;   // 忙的时候又点了「换一批」，等这次结束再补一次
let homeLastLen = 0;       // 2.0.7：上一轮的卡数，用来判断"是不是还在长"
let homeGrow = 0;          // 2.0.7：连续多少轮没新增

const HOME_NEED = 12;      // 2.0.7：首屏目标卡数，不够就继续补

async function loadHome(attempt, refresh) {
  if (homeBusy) { homePending = true; return; }   // 不丢点击，排队
  homeBusy = true;
  if (!attempt) { homeAttempt = 0; homeLastLen = 0; homeGrow = 0; }
  $('#homeView').hidden = false;
  const btn = $('#refreshBtn');
  if (btn) btn.classList.add('busy');
  if (!homeOrder.length) {
    $('#recGrid').innerHTML = Array.from({ length: 8 }, () => '<div class="skel-card"></div>').join('');
  }
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), 12000);   // 12 秒拿不到就放弃，绝不无限等
  try {
    const data = await fetch(`/api/home?foreign=${foreignParam()}${favParam()}&t=` + Date.now(),
      { signal: ctl.signal }).then(r => r.json());
    if (refresh) {
      homeOrder.forEach(id => entries.delete(id));   // 换一批：旧卡片连同缓存一起换掉
      homeOrder = [];
      homePayload = [];
      homeLastLen = 0;
      homeGrow = 0;
    }
    // 2.0.7：只补"还没上屏的"和"还空着的位置"，保证首页始终是 12 张卡，
    // 不会因为后端每次随机抽 12 首而在多轮轮询里越堆越多。
    const have = new Set(homeOrder);
    const fresh = (data.daily || []).filter(t => t && t.token && !have.has('h:' + t.token));
    const room = Math.max(0, HOME_NEED - homeOrder.length);
    ingestHome(fresh.slice(0, room));
    renderDaily();
    // 2.0.4：歌手歌单彻底和推荐解绑——推荐怎么换都不碰它，
    // 首页第一次出来时让它自己拉一批（之后只归 30 秒定时器和「换一批歌手」管）
    if (!plCur.length) refreshPlaylists(true);
    const maxTry = data.warming ? 20 : 6;
    // 2.0.7：2.0.5 起后端是"边到边写"，第一轮非空响应可能只有两三首。
    // 以前的条件是"有卡就停"，于是界面永远停在那两三首。
    // 现在改成"卡数不足 12 就继续补"，补到够数、或连续 3 轮没新增且后台已收工才停。
    if (homeOrder.length < HOME_NEED && homeAttempt < maxTry) {
      homeGrow = (homeOrder.length > homeLastLen) ? 0 : homeGrow + 1;
      homeLastLen = homeOrder.length;
      if (homeGrow < 3 || data.warming) {
        homeAttempt++;
        if (!homeOrder.length && !$('#recGrid').querySelector('.skel-card')) {
          $('#recGrid').innerHTML = Array.from({ length: 8 }, () => '<div class="skel-card"></div>').join('');
        }
        setTimeout(() => loadHome(homeAttempt), 1200);
        return;
      }
    } else if (!homeOrder.length) {
      $('#recGrid').innerHTML = '<div class="rec-loading">推荐还在路上，稍等一下或点「换一批」重试</div>';
    }
  } catch (e) {
    if (!homeOrder.length) {
      $('#recGrid').innerHTML = '<div class="rec-loading">推荐加载失败，直接搜索也能听</div>';
    }
  } finally {
    clearTimeout(timer);
    homeBusy = false;
    if (btn) btn.classList.remove('busy');
    if (homePending) { homePending = false; setTimeout(() => loadHome(0, true), 120); }
  }
}

/* 把接口返回的曲目并入 entries（首页每首当作独立条目） */
function ingestHome(list) {
  list.forEach(t => {
    if (!t || !t.token) return;
    const id = 'h:' + t.token;
    if (entries.has(id)) return;
    entries.set(id, {
      id,
      title: t.song_name,
      singers: t.singers,
      album: t.album,
      duration: t.duration,
      cover: t.cover_url,
      srcs: [srcOf(t)]
    });
    homeOrder.push(id);
    homePayload.push(t);
  });
}

function renderDaily() {
  const grid = $('#recGrid');
  grid.innerHTML = '';
  if (!homeOrder.length) {
    grid.innerHTML = '<div class="rec-loading">暂无推荐，直接搜索吧</div>';
    return;
  }
  homeOrder.forEach(id => {
    const e = entries.get(id);
    if (!e) return;
    const card = document.createElement('button');
    card.type = 'button';
    card.className = 'rec-card';
    card.dataset.id = id;
    card.innerHTML = `
      <div class="rec-cover">
        <span class="rec-ph">♪</span>
        ${e.cover ? `<img src="/api/cover/${e.srcs[0].token}" loading="lazy" onerror="this.remove()">` : ''}
        <span class="rec-play">${ICON_PLAY}</span>
      </div>
      <div class="rec-name">${esc(e.title)}</div>
      <div class="rec-artist">${esc(e.singers)}</div>
      <span class="rec-src">${esc(e.srcs[0].label)}</span>`;
    card.onclick = () => playFrom(homeOrder.slice(), id, 'home');
    grid.appendChild(card);
  });
}

/* 2.0.2：歌手歌单每 30 秒自动换一次，点「换一批」立刻换。
   以屏幕上这批为基准，保留约 45% 老面孔，其余换新（允许重复）。 */
let plCur = [];      // 屏幕上这批歌手名
let plBusy = false;  // 一次只跑一个请求
let plBusyAt = 0;    // 这次请求的开始时刻，用来兜底释放“忙”状态

/* 2.0.4：单次请求带 8 秒硬超时，避免后端刚起或忙着预热时一直挂着 */
async function fetchPlaylists(timeoutMs) {
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), timeoutMs);
  try {
    const url = `/api/playlists?n=10&foreign=${foreignParam()}&current=${encodeURIComponent(plCur.join(','))}`;
    const r = await fetch(url, { signal: ctl.signal });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    return await r.json();
  } finally {
    clearTimeout(timer);
  }
}

function renderPlaylists(list) {
  const grid = $('#plGrid');
  grid.innerHTML = '';
  list.forEach((p) => {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = 'pl-card';
    b.innerHTML = `<div class="pl-title">${esc(p.title)}</div>
      <div class="pl-desc">${esc(p.desc)}</div>
      <span class="pl-go">全部歌曲 →</span>`;
    b.onclick = () => {
      $('#searchInput').value = p.kw;
      runSearch();
    };
    grid.appendChild(b);
  });
  plCur = list.map(p => p.kw);      // 下次以这批为基准换
  schedulePl();                     // 换完重新开始 30 秒计时
}

async function refreshPlaylists(silent) {
  if (plBusy) {
    // 正在换：15 秒内给个反馈，超过 15 秒认为上一次挂死了，强制放行
    if (Date.now() - plBusyAt < 15000) {
      if (!silent) toast('正在换，稍等');
      return;
    }
    plBusy = false;
  }
  plBusy = true; plBusyAt = Date.now();
  const btn = $('#plRefresh');
  if (btn && !silent) { btn.classList.add('busy'); btn.disabled = true; }
  try {
    let d = null;
    try {
      d = await fetchPlaylists(8000);
    } catch (e1) {
      d = await fetchPlaylists(8000);   // 失败自动重试一次，网络抖一下不至于白点
    }
    if (d && Array.isArray(d.playlists) && d.playlists.length) {
      renderPlaylists(d.playlists);
      if (!silent) toast('换一批歌手');
    } else if (!silent) {
      toast('网络慢，再点一次');
    }
  } catch (e) {
    // 两次都没拿到：屏幕上这批原样留着，不清空
    if (!silent) toast('网络慢，再点一次');
  } finally {
    plBusy = false;    // 不管成功失败都复位，免得卡在“忙”状态后再也不自动换
    if (btn && !silent) { btn.classList.remove('busy'); btn.disabled = false; }
    if (!plTimer) schedulePl();     // 万一这条链路断了，保底把 30 秒计时接上
  }
}

/* 自动轮换：每次换完（含手动点「换一批」）重新计时 30 秒；
   首页不可见或页面在后台就暂停，回到首页再重新计。 */
let plTimer = 0;
function schedulePl() {
  if (plTimer) clearTimeout(plTimer);
  plTimer = setTimeout(async () => {
    plTimer = 0;
    if (document.hidden || $('#homeView').hidden) return;   // 暂停，等回首页再排
    try { await refreshPlaylists(true); } catch (e) { /* 出错也要继续排下一轮 */ }
    if (!plTimer) schedulePl();
  }, 30000);
}
document.addEventListener('visibilitychange', () => {
  if (!document.hidden && !$('#homeView').hidden && !plTimer) schedulePl();
});

/* ---------------------------- 视图切换 ---------------------------- */
function showHomeView() {
  $('#searchView').hidden = true;
  $('#favView').hidden = true;
  $('#homeView').hidden = false;
  $('#homeBtn').classList.add('on');
  $('#favBtn').classList.remove('on');
  setStatus(false, '');            // 回主页清掉搜索计数（顶栏那一行已取消，这里兼容旧调用）
  $('#searchSub').textContent = ''; // 结果区标题里的「N 首 · 合并 M 条」也一起清，下次搜索不会先闪旧数字
  document.querySelectorAll('.row.playing').forEach(r => r.classList.remove('playing'));
  if (!homeOrder.length) loadHome();
  if (!plCur.length) refreshPlaylists(true);   // 歌单还没拉成功的话，回首页补一次
  if (!plTimer) schedulePl();       // 回到首页接着计 30 秒
}
function showSearchView() {
  $('#searchView').hidden = false;
  $('#homeView').hidden = true;
  $('#favView').hidden = true;
  $('#homeBtn').classList.remove('on');
  $('#favBtn').classList.remove('on');
}
/* 2.0.1：「我喜欢」独立成页，入口在顶栏「主页」右边 */
function showFavView() {
  $('#searchView').hidden = true;
  $('#homeView').hidden = true;
  $('#favView').hidden = false;
  $('#homeBtn').classList.remove('on');
  $('#favBtn').classList.add('on');
  renderFavSection();
  window.scrollTo({ top: 0, behavior: 'auto' });
}

/* ------------------------------------------------------------------ */
/* 我的关注（长按「发现」1.2 秒唤出；纯本地保存，不联网）              */
/* ------------------------------------------------------------------ */
function readList(key) {
  try {
    const v = JSON.parse(localStorage.getItem(key) || '[]');
    return Array.isArray(v) ? v.filter(x => typeof x === 'string' && x.trim()) : [];
  } catch (e) { return []; }
}
function writeList(key, arr) { localStorage.setItem(key, JSON.stringify(arr.slice(0, 12))); }

let favSingers = readList('st_fav');
let kwSubs = readList('st_kw');

function favParam() { return favSingers.length ? '&fav=' + encodeURIComponent(favSingers.join(',')) : ''; }

function renderFavChips() {
  const box = $('#favChips');
  box.innerHTML = favSingers.length ? '' : '<span class="fs-empty">还没关注谁</span>';
  favSingers.forEach((name, i) => {
    const chip = document.createElement('span');
    chip.className = 'fs-chip';
    chip.innerHTML = `<span>${esc(name)}</span><button type="button" aria-label="移除">×</button>`;
    chip.querySelector('button').onclick = () => {
      favSingers.splice(i, 1);
      writeList('st_fav', favSingers);
      renderFavChips();
      homeOrder = []; homePayload = []; loadHome();
    };
    box.appendChild(chip);
  });
}
function renderKwChips() {
  const box = $('#kwChips');
  box.innerHTML = kwSubs.length ? '' : '<span class="fs-empty">还没订阅关键词</span>';
  kwSubs.forEach((kw, i) => {
    const chip = document.createElement('span');
    chip.className = 'fs-chip kw';
    chip.innerHTML = `<button type="button" class="fs-chip-go">${esc(kw)}</button><button type="button" class="fs-x" aria-label="移除">×</button>`;
    chip.querySelector('.fs-chip-go').onclick = () => { closeSheet(); $('#searchInput').value = kw; runSearch(); };
    chip.querySelector('.fs-x').onclick = () => { kwSubs.splice(i, 1); writeList('st_kw', kwSubs); renderKwChips(); };
    box.appendChild(chip);
  });
}
function openSheet() { renderFavChips(); renderKwChips(); $('#favSheet').hidden = false; }
function closeSheet() { $('#favSheet').hidden = true; }
function openDbg() { renderMediaLog(); $('#dbgSheet').hidden = false; }
function closeDbg() { $('#dbgSheet').hidden = true; }
$('#dbgClose').onclick = closeDbg;
$('#fsClose').onclick = closeSheet;
$('#favForm').addEventListener('submit', (e) => {
  e.preventDefault();
  const v = $('#favInput').value.trim();
  if (!v) return;
  if (!favSingers.includes(v)) {
    favSingers.unshift(v);
    favSingers = favSingers.slice(0, 12);
    writeList('st_fav', favSingers);
    renderFavChips();
    homeOrder = []; homePayload = []; loadHome();
  }
  $('#favInput').value = '';
});
$('#kwForm').addEventListener('submit', (e) => {
  e.preventDefault();
  const v = $('#kwInput').value.trim();
  if (!v) return;
  if (!kwSubs.includes(v)) {
    kwSubs.unshift(v);
    kwSubs = kwSubs.slice(0, 12);
    writeList('st_kw', kwSubs);
    renderKwChips();
  }
  $('#kwInput').value = '';
});
/* v1.7.3 长按工具：按住 0.7 秒触发，移动超 10px 取消，吞掉系统长按菜单 */
const LONG_PRESS_MS = 700;
function bindLongPress(el, onFire) {
  if (!el) return;
  let timer = null, sx = 0, sy = 0, fired = false;
  const clear = () => { if (timer) { clearTimeout(timer); timer = null; } };
  el.addEventListener('pointerdown', (e) => {
    if (e.button && e.button !== 0) return;
    fired = false; sx = e.clientX; sy = e.clientY; clear();
    timer = setTimeout(() => { fired = true; timer = null; onFire(); }, LONG_PRESS_MS);
  });
  el.addEventListener('pointermove', (e) => {
    if (!timer) return;
    if (Math.abs(e.clientX - sx) > 10 || Math.abs(e.clientY - sy) > 10) clear();
  });
  ['pointerup', 'pointerleave', 'pointercancel'].forEach((ev) => el.addEventListener(ev, clear));
  el.addEventListener('contextmenu', (e) => e.preventDefault());
  el.addEventListener('selectstart', (e) => e.preventDefault());
  el.addEventListener('dragstart', (e) => e.preventDefault());
  el.__lpFired = () => fired;
  el.__lpReset = () => { fired = false; };
}
/* 长按「发现」→ 我的关注；短按仍回首页 */
(function initHomeBtn() {
  const btn = $('#homeBtn');
  bindLongPress(btn, openSheet);
  btn.addEventListener('click', (e) => {
    if (btn.__lpFired()) { btn.__lpReset(); e.preventDefault(); e.stopPropagation(); return; }
    showHomeView();
  });
})();
/* 长按左上角图标 → 调试抽屉（短按无反应） */
(function initBrandMark() {
  const mark = $('#brandMark');
  bindLongPress(mark, openDbg);
  mark.addEventListener('click', () => { mark.__lpReset(); });
})();
/* 桌面端备用入口：Ctrl+Shift+D */
document.addEventListener('keydown', (e) => {
  if (e.ctrlKey && e.shiftKey && (e.key === 'D' || e.key === 'd')) {
    e.preventDefault();
    if ($('#favSheet').hidden) openSheet(); else closeSheet();
  }
});
$('#backBtn').onclick = showHomeView;
$('#favBack').onclick = showHomeView;
$('#favBtn').onclick = showFavView;
$('#refreshBtn').onclick = () => {
  $('#refreshBtn').classList.add('busy');
  setTimeout(() => $('#refreshBtn').classList.remove('busy'), 900);
  loadHome(0, true);
};
$('#plRefresh').onclick = () => refreshPlaylists();

/* 深/浅色切换：点按钮弹菜单，电脑两档、手机三档 */
(function () {
  const btn = $('#themeBtn'), menu = $('#themeMenu'), sys = $('#themeSysOpt');
  if (!btn || !menu) return;
  if (!IS_ANDROID && sys) sys.style.display = 'none';
  btn.onclick = (e) => { e.stopPropagation(); menu.hidden = !menu.hidden; };
  menu.querySelectorAll('button').forEach(b => {
    b.onclick = () => { setTheme(b.dataset.mode); menu.hidden = true; };
  });
  document.addEventListener('click', (e) => {
    if (!menu.hidden && !menu.contains(e.target) && e.target !== btn) menu.hidden = true;
  });
  applyTheme();
})();
$('#luckyBtn').onclick = () => {
  if (!homeOrder.length) { loadHome(); return; }
  const pick = homeOrder[Math.floor(Math.random() * homeOrder.length)];
  playFrom(homeOrder.slice(), pick, 'home');
};
$('#searchInput').addEventListener('keydown', (e) => {
  if (e.key === 'Escape') { e.preventDefault(); showHomeView(); }
});

/* ------------------------------------------------------------------ */
/* 搜索（SSE 流式 + 同曲多源合并）                                     */
/* ------------------------------------------------------------------ */
$('#searchForm').addEventListener('submit', (e) => { e.preventDefault(); runSearch(); });

let srcFilterOn = new Set();     // 空的表示不过滤
let searchLabels = new Set();    // 本次搜索出现过的来源

function buildSrcFilter() {
  const wrap = $('#srcFilter');
  const labels = [...searchLabels];
  wrap.innerHTML = '';
  if (labels.length < 2) return;
  const all = document.createElement('button');
  all.type = 'button';
  all.className = 'src-chip' + (srcFilterOn.size ? '' : ' on');
  all.textContent = '全部';
  all.onclick = () => { srcFilterOn.clear(); buildSrcFilter(); applyRowFilter(); };
  wrap.appendChild(all);
  labels.forEach(lb => {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = 'src-chip' + (srcFilterOn.has(lb) ? ' on' : '');
    b.textContent = lb;
    b.onclick = () => {
      if (srcFilterOn.has(lb)) srcFilterOn.delete(lb); else srcFilterOn.add(lb);
      if (!srcFilterOn.size) srcFilterOn.clear();
      buildSrcFilter();
      applyRowFilter();
    };
    wrap.appendChild(b);
  });
}

function applyRowFilter() {
  document.querySelectorAll('#results .row').forEach(row => {
    const e = entries.get(row.dataset.id);
    if (!e) return;
    if (!srcFilterOn.size) { row.hidden = false; return; }
    row.hidden = !e.srcs.some(s => srcFilterOn.has(s.label));
  });
}

function runSearch() {
  const q = $('#searchInput').value.trim();
  if (!q) return;
  if (searchES) { searchES.close(); searchES = null; toast('重新搜索…'); }

  lastSearchQuery = q;
  // 只重置队列与本次搜索结果，不动正在播放的曲目引用（否则按下一首会跳回第一首）
  queue = currentId ? [currentId] : [];
  queueMode = 'search';
  searchRowIds = new Set();
  srcFilterOn.clear();
  searchLabels.clear();
  $('#results').innerHTML = '';
  $('#srcFilter').innerHTML = '';
  $('#placeholder').hidden = true;
  $('#resultsHead').hidden = false;
  $('#searchKw').textContent = '“' + q + '”';
  showSearchView();

  const srcs = activeSources();
  const pending = new Set(srcs);
  const labels = {};
  let count = 0;
  let groups = 0;
  let finished = false;
  setStatus(true, '搜索中…');

  const url = `/api/search?q=${encodeURIComponent(q)}&sources=${srcs.join(',')}`;
  const es = new EventSource(url);
  searchES = es;

  function renderProgress() {
    const names = [...pending].map(s => labels[s] || s);
    const text = (groups ? `已找到 ${groups} 首` : '搜索中') +
      (names.length ? ` · 还在收 ${names.join('、')}` : ' · 正在整理同曲多源');
    setStatus(true, text);
    $('#searchSub').textContent = text;
  }

  es.addEventListener('result', (ev) => {
    const t = JSON.parse(ev.data);
    count++;
    const lb = t.source || '?';
    if (!searchLabels.has(lb)) { searchLabels.add(lb); buildSrcFilter(); }
    if (mergeResult(t)) groups++;
    renderProgress();
  });
  es.addEventListener('source_start', (ev) => {
    try { const d = JSON.parse(ev.data); labels[d.source] = d.label; } catch (e) {}
  });
  es.addEventListener('source_done', (ev) => {
    const d = JSON.parse(ev.data);
    pending.delete(d.source);
    renderProgress();
  });
  es.addEventListener('source_error', (ev) => {
    const d = JSON.parse(ev.data);
    pending.delete(d.source);
    renderProgress();
  });
  es.addEventListener('done', () => {
    finished = true;
    es.close(); searchES = null;
    $('#searchBtn').disabled = false;
    $('#searchBtn').classList.remove('busy');
    if (!groups) {
      if (count > 0) {
        // 服务端有返回，但都被同曲合并/过滤掉了，别误报“没找到”
        setStatus(false, `共 0 首 · 过滤 ${count} 条重复`);
        $('#searchSub').textContent = `0 首 · 过滤 ${count} 条重复`;
        $('#resultsHead').hidden = false;
        $('#placeholder').hidden = true;
      } else {
        $('#resultsHead').hidden = true;
        $('#placeholder').hidden = false;
        $('#placeholder').querySelector('h2').textContent = '没有找到结果';
        $('#placeholder').querySelector('p').textContent = '试试只搜歌名、换个说法，或在上方少勾几个音乐源（慢源拖累了结果时）再搜一次。';
        setStatus(false, '');
        $('#searchSub').textContent = '';
      }
    } else {
      const merged = count - groups;
      setStatus(false, `共 ${groups} 首` + (merged > 0 ? ` · 合并 ${merged} 条同曲` : ''));
      $('#searchSub').textContent = `${groups} 首` + (merged > 0 ? ` · 合并 ${merged} 条同曲` : '');
    }
    applyRowFilter();
  });
  es.onerror = () => {
    if (finished) return;
    es.close(); searchES = null;
    $('#searchBtn').disabled = false;
    setStatus(false, groups ? `共 ${groups} 首` : '');
    if (!groups) toast('搜索连接中断，请重试');
  };
}

/* 同曲多源合并：本次搜索还没建过行就建行，建过就只追加来源 */
function mergeResult(t) {
  const id = normText(t.song_name) + '|' + normText(t.singers);
  const tag = verTag(t.song_name) || verTag(t.singers);
  const src = srcOf(t);
  let e = entries.get(id);
  if (!e) {
    e = {
      id,
      title: t.song_name,
      singers: t.singers,
      album: t.album,
      duration: t.duration,
      cover: t.cover_url,
      srcs: [src],
      tags: tag ? [tag] : []
    };
    entries.set(id, e);
  } else {
    if (!e.srcs.some(s => s.token === src.token)) {
      e.srcs.push(src);
      sortSrcs(e.srcs);
    }
    if (tag && !e.tags.includes(tag)) e.tags.push(tag);
  }
  if (!queue.includes(id)) queue.push(id);

  if (searchRowIds.has(id)) {   // 本次已经有一行了，只更新来源标签
    updateRow(e);
    return false;
  }
  searchRowIds.add(id);
  addRow(e);                    // 新搜索的 DOM 是空的，老条目也要重新画出来
  pruneEntries();
  return true;
}

/* 曲目表别无限涨：超过上限按插入顺序清掉不在队列/不在播放的 */
function pruneEntries() {
  const LIMIT = 600;
  if (entries.size <= LIMIT) return;
  const keep = new Set(queue);
  if (currentId) keep.add(currentId);
  for (const key of entries.keys()) {
    if (entries.size <= LIMIT) break;
    if (!keep.has(key)) entries.delete(key);
  }
}

function cleanAlbum(a) {
  const s = String(a == null ? '' : a).trim();
  if (!s || /^(null|none|undefined|-|0)$/i.test(s)) return '—';
  return s;
}

function setStatus(busy, text) {
  /* v1.8.4：搜索进度与「共 N 首 · 合并 M 条同曲」只保留结果区标题那一处（#searchSub），
     顶栏不再重复显示，避免同时出现两行同样的统计。函数保留为空壳，调用点无需改动。 */
}

/* ------------------------------------------------------------------ */
/* 结果行                                                              */
/* ------------------------------------------------------------------ */
function addRow(e) {
  const li = document.createElement('li');
  li.className = 'row';
  li.dataset.id = e.id;
  const cover = e.cover
    ? `<img src="/api/cover/${e.srcs[0].token}" loading="lazy" onerror="this.style.display='none';this.nextElementSibling.style.display='grid'"><span class="ph" style="display:none">♪</span>`
    : `<span class="ph">♪</span>`;
  li.innerHTML = `
    <div class="r-cover">
      ${cover}
      <span class="eq"><i></i><i></i><i></i></span>
    </div>
    <div class="r-title">
      <div class="name">${esc(e.title)}</div>
      <div class="artist">${esc(e.singers)}</div>
    </div>
    <div class="r-album">${esc(cleanAlbum(e.album))}</div>
    <div class="r-dur">${esc(e.duration) || '—'}</div>
    <div class="r-size ${e.srcs.some(s => s.lossless) ? 'lossless' : ''}">${sizeText(e)}</div>
    <div class="r-src"><span class="tag">${srcText(e)}</span></div>
    <div class="r-act">
      <button class="a-fav${isFav(e) ? ' on' : ''}" title="喜欢">${isFav(e) ? ICON_HEART_ON : ICON_HEART}</button>
      <button class="a-play a-queue" title="加入播放列表">${ICON_QUEUE}</button>
      <button class="a-dl" title="下载">${ICON_DL}</button>
    </div>`;
  li.onclick = () => playEntry(e.id, 0);
  li.querySelector('.a-fav').onclick = (ev) => { ev.stopPropagation(); toggleFav(e); };
  li.querySelector('.a-queue').onclick = (ev) => { ev.stopPropagation(); addToQueue(e.id); };
  li.querySelector('.a-dl').onclick = (ev) => { ev.stopPropagation(); startDownload(e.id, ev.currentTarget); };
  $('#results').appendChild(li);
}

/* 搜索结果右侧「加入播放列表」 */
function addToQueue(id) {
  if (!id) return;
  if (queue.includes(id)) { toast('已经在列表里了'); return; }
  queue.push(id);
  queueMode = 'list';          // 自己建的列表：播完循环，不再续播新歌
  renderQueue();
  toast('已加入播放列表');
}

function sizeText(e) {
  const s = e.srcs.find(x => x.lossless) || e.srcs[0];
  return s && s.size ? s.size.toFixed(1) + (s.lossless ? 'MB·无损' : 'MB') : '—';
}
function srcText(e) {
  const n = e.srcs.length;
  const main = e.srcs[0].label;
  return n > 1 ? `${main} +${n - 1}` : main;
}

function updateRow(e) {
  const row = document.querySelector(`#results .row[data-id="${CSS.escape(e.id)}"]`);
  if (!row) return;
  const tag = row.querySelector('.r-src .tag');
  if (tag) tag.textContent = srcText(e);
  if (e.tags.length > 1) tag.textContent += ` ·${e.tags.length}版`;
  const sizeEl = row.querySelector('.r-size');
  if (sizeEl) {
    sizeEl.textContent = sizeText(e);
    sizeEl.classList.toggle('lossless', e.srcs.some(s => s.lossless));
  }
}

/* ================================================================== */
/* v2.0.0 「我喜欢」：存本机 localStorage，播放时按歌名+歌手重新解析      */
/* ================================================================== */
const FAVKEY = 'st_favs_200';
let favs = [];

function loadFavs() {
  try {
    const arr = JSON.parse(localStorage.getItem(FAVKEY) || '[]');
    favs = Array.isArray(arr) ? arr.filter(x => x && x.title).slice(0, 800) : [];
  } catch (e) { favs = []; }
}
function saveFavs() {
  try { localStorage.setItem(FAVKEY, JSON.stringify(favs.slice(0, 800))); } catch (e) { /* 存不下就算了 */ }
}
function favKeyOf(title, singers) { return normText(title) + '|' + normText(singers); }
function findFav(title, singers) {
  const k = favKeyOf(title, singers);
  return favs.find(f => f.k === k) || null;
}
function isFav(e) { return !!(e && e.title && findFav(e.title, e.singers)); }

function toggleFav(e) {
  if (!e || !e.title) return;
  const k = favKeyOf(e.title, e.singers);
  const i = favs.findIndex(f => f.k === k);
  if (i >= 0) {
    favs.splice(i, 1);
    saveFavs(); renderFavState();
    toast('已取消喜欢');
    return;
  }
  const s = (e.srcs && e.srcs[0]) || {};
  favs.unshift({
    k,
    title: e.title || '',
    singers: e.singers || '',
    album: e.album || '',
    duration: e.duration || '',
    cover: e.cover || '',
    label: s.label || '',
    ts: Date.now()
  });
  saveFavs(); renderFavState();
  toast('已加入我喜欢');
}

/* 红心状态同步：搜索结果行、播放条、首页「我喜欢」卡片 */
function renderFavState() {
  document.querySelectorAll('#results .row').forEach(row => {
    const e = entries.get(row.dataset.id);
    const b = row.querySelector('.a-fav');
    if (!b) return;
    const on = isFav(e);
    b.classList.toggle('on', on);
    b.innerHTML = on ? ICON_HEART_ON : ICON_HEART;
  });
  const cur = currentId ? entries.get(currentId) : null;
  const nb = $('#npFav');
  if (nb) {
    const on = isFav(cur);
    nb.classList.toggle('on', on);
    nb.innerHTML = on ? ICON_HEART_ON : ICON_HEART;
    nb.title = on ? '取消喜欢' : '喜欢';
  }
  renderFavSection();
}

function renderFavSection() {
  const grid = $('#favGrid');
  if (!grid) return;
  const cnt = $('#favCount');
  if (cnt) cnt.textContent = favs.length ? ` · ${favs.length} 首` : '';
  if (!favs.length) {
    grid.innerHTML = '<div class="fav-empty">还没有收藏。搜索后点歌曲右边的 ♡ 就会出现在这里。</div>';
    return;
  }
  grid.innerHTML = '';
  favs.forEach(f => {
    const card = document.createElement('button');
    card.type = 'button';
    card.className = 'rec-card';
    card.dataset.fk = f.k;
    card.innerHTML = `
      <div class="rec-cover">
        <span class="rec-ph">♪</span>
        ${f.cover ? `<img src="${esc(f.cover)}" loading="lazy" onerror="this.remove()">` : ''}
        <span class="rec-play">${ICON_PLAY}</span>
        <span class="fav-x" title="取消喜欢">♥</span>
      </div>
      <div class="rec-name">${esc(f.title)}</div>
      <div class="rec-artist">${esc(f.singers)}</div>
      <span class="rec-src">${esc(f.label || '收藏')}</span>`;
    card.onclick = () => playFav(f);
    const x = card.querySelector('.fav-x');
    if (x) x.onclick = (ev) => {
      ev.stopPropagation();
      const i = favs.findIndex(y => y.k === f.k);
      if (i >= 0) { favs.splice(i, 1); saveFavs(); renderFavState(); toast('已取消喜欢'); }
    };
    grid.appendChild(card);
  });
}

/* 按歌名+歌手+时长去后端重新解析出一条可播地址 */
async function resolveFavById(id) {
  if (!id || id.indexOf('f:') !== 0) return false;
  if (entries.has(id)) return true;
  const k = id.slice(2);
  const f = favs.find(x => x.k === k);
  if (!f) return false;
  toast('正在取地址…');
  try {
    const url = '/api/resolve?title=' + encodeURIComponent(f.title)
      + '&artist=' + encodeURIComponent(f.singers || '')
      + '&dur=' + encodeURIComponent(f.duration || '')
      + '&sources=' + encodeURIComponent(activeSources().join(','));
    const d = await fetch(url).then(r => r.json());
    const t = (d && d.tracks || [])[0];
    if (!t) return false;
    entries.set(id, {
      id,
      title: t.song_name || f.title,
      singers: t.singers || f.singers || '',
      album: t.album || f.album || '',
      duration: t.duration || f.duration || '',
      cover: t.cover_url || f.cover || '',
      srcs: [srcOf(t)],
      tags: [],
      fromFav: true
    });
    return true;
  } catch (e) { return false; }
}

function playFav(f) {
  const id = 'f:' + f.k;
  queue = favs.map(x => 'f:' + x.k);
  queueMode = 'fav';
  playEntry(id, 0);
}

$('#favAddAll').onclick = () => {
  if (!favs.length) { toast('还没有收藏的歌'); return; }
  let n = 0;
  favs.forEach(f => {
    const id = 'f:' + f.k;
    if (!queue.includes(id)) { queue.push(id); n++; }
  });
  queueMode = 'list';
  renderQueue(); renderFavState();
  toast(n ? `已加入 ${n} 首到播放列表` : '都已经在列表里了');
};
$('#npFav').onclick = () => {
  const e = currentId ? entries.get(currentId) : null;
  if (!e) { toast('还没在放歌'); return; }
  toggleFav(e);
};

loadFavs();
renderFavSection();

/* ------------------------------------------------------------------ */
/* 播放 + 可视化                                                       */
/* ------------------------------------------------------------------ */
let audioCtx = null, analyser = null, srcNode = null, vizData = null, vizRAF = null;

function ensureAudioGraph() {
  if (audioCtx) return;
  const AC = window.AudioContext || window.webkitAudioContext;
  audioCtx = new AC();
  srcNode = audioCtx.createMediaElementSource(audio);
  analyser = audioCtx.createAnalyser();
  analyser.fftSize = 128;
  analyser.smoothingTimeConstant = 0.8;
  srcNode.connect(analyser);
  analyser.connect(audioCtx.destination);
  vizData = new Uint8Array(analyser.frequencyBinCount);
  drawViz();
}

function playFrom(ids, id, mode) {
  if (ids && ids.length) queue = ids.slice();
  queueMode = mode || 'search';
  playEntry(id, 0);
}

function playEntry(id, alt) {
  const e = entries.get(id);
  if (!e) {
    // 「我喜欢」里的条目只存了歌名/歌手，播放前按需向后端重新解析
    if (id && id.indexOf('f:') === 0) {
      resolveFavById(id).then((ok) => {
        if (ok) playEntry(id, alt);
        else toast('这首暂时搜不到，换一首试试');
      });
    }
    return;
  }
  const src = e.srcs[alt];
  if (!src) { step(1); return; }
  currentId = id;
  currentAlt = alt;
  ensureAudioGraph();
  if (audioCtx.state === 'suspended') audioCtx.resume();

  audio.src = `/api/stream/${src.token}`;
  audio.play().catch(() => toast('无法播放该曲目'));

  $('#player').dataset.empty = 'false';
  $('#npTitle').textContent = e.title || '未知曲目';
  $('#npArtist').textContent = (e.singers || '') + ` · ${src.label} 解析中…`;
  const cv = $('#npCover');
  cv.innerHTML = `<div class="np-cover-fallback">♪</div>`;
  if (e.cover) {
    const img = new Image();
    img.onload = () => { cv.innerHTML = ''; cv.appendChild(img); };
    img.src = `/api/cover/${src.token}`;
  }

  document.querySelectorAll('.row.playing').forEach(r => r.classList.remove('playing'));
  const row = document.querySelector(`#results .row[data-id="${CSS.escape(id)}"]`);
  if (row) row.classList.add('playing');
  document.querySelectorAll('.rec-card.playing').forEach(c => c.classList.remove('playing'));
  const card = document.querySelector(`.rec-card[data-id="${CSS.escape(id)}"]`);
  if (card) card.classList.add('playing');

  loadLyrics(src.token);
  if ($('#queueSheet').hidden === false) renderQueue();
  renderFavState();
  setTimeout(topUpQueue, 1200);   // 2.0.2：播一首看一眼后面还剩几首
}

function step(dir) {
  if (!currentId) { ensureQueue(); if (queue.length) { playEntry(queue[0], 0); return; } }
  if (!currentId) return;

  /* 随机：洗一副牌按顺序抽，抽完重洗（上一首/下一首都走这里） */
  if (playOrder === 'shuffle') {
    const pool = queue.filter(id => entries.has(id) || id.indexOf('f:') === 0);
    if (!pool.length) return;
    shuffleDeck = shuffleDeck.filter(id => pool.includes(id) && id !== currentId);
    if (!shuffleDeck.length) {
      shuffleDeck = pool.filter(id => id !== currentId);
      for (let k = shuffleDeck.length - 1; k > 0; k--) {
        const j = Math.floor(Math.random() * (k + 1));
        const t = shuffleDeck[k]; shuffleDeck[k] = shuffleDeck[j]; shuffleDeck[j] = t;
      }
    }
    const pick = shuffleDeck.shift();
    if (pick) playEntry(pick, 0);
    return;
  }

  const i = queue.indexOf(currentId);
  const next = queue[i + dir];
  if (next) { playEntry(next, 0); return; }
  if (dir > 0) {
    if (queueMode === 'home') { refillQueue(); return; }   // 只有首页推荐流会续播新歌
    if (queue.length) playEntry(queue[0], 0);              // 搜索 / 自建列表 / 我喜欢：播完循环
  }
}

/* 推荐列表播完了：向后端要点新歌续上，实在没有就重排已听的歌继续放 */
async function refillQueue() {
  const seen = new Set(homePayload.map(t => t.token));
  setStatus(true, '正在补充下一批…');
  try {
    const d = await fetch(`/api/more?seen=${encodeURIComponent([...seen].join(','))}&n=6&foreign=${foreignParam()}`)
      .then(r => r.json());
    const list = (d.tracks || []).filter(t => !seen.has(t.token));
    if (list.length) {
      refillTries = 0;
      const firstBefore = homeOrder.length;
      ingestHome(list);
      const added = homeOrder.slice(firstBefore);
      added.forEach(id => queue.push(id));
      if (!$('#homeView').hidden) renderDaily();
      setStatus(false, '');
      toast('续上 ' + list.length + ' 首');
      playEntry(added[0], 0);
      return;
    }
  } catch (e) { /* 忽略，走重试 */ }

  if (refillTries < 3) {
    refillTries++;
    setTimeout(refillQueue, 3000);
    return;
  }
  refillTries = 0;
  setStatus(false, '');
  const rest = homeOrder.filter(id => id !== currentId);
  if (rest.length) {
    queue = homeOrder.slice();
    queueMode = 'home';
    playEntry(rest[0], 0);
  }
}

/* ================================================================== */
/* 2.0.2 按剩余量补货：不连着刷，快不够了才补一批                       */
/* ================================================================== */
const HOME_LOW = 2;      // 队列里“还没播”的剩这么多，就该补了
const HOME_BATCH = 6;    // 每次补几首
let topUpBusy = false;

/* 当前歌后面还剩几首没播 */
function remainCount() {
  const i = queue.indexOf(currentId);
  return i < 0 ? 0 : queue.length - 1 - i;
}

async function topUpQueue() {
  if (topUpBusy) return;
  if (queueMode !== 'home') return;      // 自建列表 / 搜索 / 我喜欢：播完循环，不追加
  if (!currentId) return;
  if (remainCount() > HOME_LOW) return;
  topUpBusy = true;
  const seen = new Set(homePayload.map(t => t.token));
  try {
    const d = await fetch(`/api/more?seen=${encodeURIComponent([...seen].join(','))}&n=${HOME_BATCH}&foreign=${foreignParam()}`)
      .then(r => r.json());
    const list = (d.tracks || []).filter(t => !seen.has(t.token));
    if (!list.length) return;
    const before = homeOrder.length;
    ingestHome(list);
    const added = homeOrder.slice(before);
    added.forEach(id => { if (!queue.includes(id)) queue.push(id); });
    if (!$('#homeView').hidden) renderDaily();
    if (added.length) toast('预存 ' + added.length + ' 首');
  } catch (e) {
    /* 网络不好就算了，下次还剩得少会再试 */
  } finally {
    topUpBusy = false;
  }
}

/* 兜底：播放中每 30 秒看一眼要不要补，只在“剩得少”的时候动 */
setInterval(() => {
  if (audio.paused) return;
  if ($('#homeView').hidden) return;
  topUpQueue();
}, 30000);

/* 告诉后端当前是不是在播放，暂停就不再补货 */
function signalActive(on) {
  fetch(`/api/active?on=${on ? 1 : 0}`).catch(() => {});
}

/* 还没点过任何卡片时，播放键/上一首下一首也要能用：直接把首页推荐灌进队列 */
function ensureQueue() {
  if (!queue.length && homeOrder.length) {
    queue = homeOrder.slice();
    queueMode = 'home';
  }
}

$('#playBtn').onclick = () => {
  if (!currentId) { ensureQueue(); if (queue.length) playEntry(queue[0], 0); return; }
  if (audio.paused) {
    if (audioCtx && audioCtx.state === 'suspended') audioCtx.resume();
    audio.play();
  } else {
    audio.pause();
  }
};
$('#prevBtn').onclick = () => step(-1);
$('#nextBtn').onclick = () => step(1);
audio.addEventListener('ended', () => {
  if (playOrder === 'single') { try { audio.currentTime = 0; } catch (e) {} audio.play(); return; }
  step(1);
});

/* ---------------- 播放模式：顺序 / 随机 / 单曲循环 ---------------- */
const ORDER_LABEL = { order: '顺序播放', shuffle: '随机播放', single: '单曲循环' };
function applyOrder() {
  const btns = [$('#modeBtn'), $('#modeBtnR')].filter(Boolean);
  btns.forEach(b => {
    b.dataset.mode = playOrder;
    b.title = ORDER_LABEL[playOrder];
    b.innerHTML = playOrder === 'shuffle' ? ICON_SHUFFLE : playOrder === 'single' ? ICON_SINGLE : ICON_ORDER;
    b.classList.toggle('on', playOrder !== 'order');
  });
}
(function initOrder() {
  const saved = localStorage.getItem('st_order');
  if (saved === 'shuffle' || saved === 'single' || saved === 'order') playOrder = saved;
  applyOrder();
})();
function cycleOrder() {
  playOrder = playOrder === 'order' ? 'shuffle' : playOrder === 'shuffle' ? 'single' : 'order';
  shuffleDeck = [];
  try { localStorage.setItem('st_order', playOrder); } catch (e) {}
  applyOrder();
  toast(ORDER_LABEL[playOrder]);
}
$('#modeBtn').onclick = cycleOrder;
$('#modeBtnR').onclick = cycleOrder;
audio.addEventListener('play', () => { syncPlayIcon(true); signalActive(true); });
audio.addEventListener('pause', () => { syncPlayIcon(false); signalActive(false); });

/* ================================================================== */
/* v1.7.0 系统媒体控制：蓝牙耳机 / 车机 AVRCP / 桌面全局媒体键         */
/* ================================================================== */
const mediaLog = [];
function mlog(text) {
  const d = new Date();
  const p = (n) => String(n).padStart(2, '0');
  mediaLog.push(`${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())} ${text}`);
  if (mediaLog.length > 20) mediaLog.shift();
  renderMediaLog();
}
window.mlog = mlog;
function renderMediaLog() {
  const box = $('#mediaLog');
  if (!box) return;
  box.innerHTML = mediaLog.length
    ? mediaLog.map((x) => `<div class="mlog-row">${esc(x)}</div>`).join('')
    : '<div class="mlog-row dim">暂无记录</div>';
  box.scrollTop = box.scrollHeight;
}

window.mediaCmd = function (cmd) {
  mlog('收到按键: ' + cmd);
  try {
    if (cmd === 'play') { if (audio.paused) $('#playBtn').click(); }
    else if (cmd === 'pause') { if (!audio.paused) $('#playBtn').click(); }
    else if (cmd === 'toggle') { $('#playBtn').click(); }
    else if (cmd === 'next') { $('#nextBtn').click(); }
    else if (cmd === 'prev') { $('#prevBtn').click(); }
    else { mlog('未知指令'); return 'noop'; }
    const st = audio.paused ? 'paused' : 'playing';
    mlog('执行后: ' + st + (currentId ? ' · ' + (entries.get(currentId) || {}).title : ''));
    return st;
  } catch (e) { mlog('执行出错'); return 'error'; }
};
window.mediaSeek = function (sec) {
  try {
    if (audio.duration) audio.currentTime = Math.max(0, Math.min(Number(sec) || 0, audio.duration - 0.3));
  } catch (e) {}
};
/* 把当前曲目和播放状态同步给安卓原生（桌面端没有 Native，直接跳过） */
function pushNative() {
  const N = window.Native;
  if (!N || !N.setNowPlaying) return;
  const e = currentId ? entries.get(currentId) : null;
  const lrc = ($('#npLyricIn') && $('#npLyricIn').textContent || '').trim().slice(0, 40);
  try {
    N.setNowPlaying(e ? (e.title || '') : '', e ? (e.singers || '') : '',
      audio.paused ? 0 : 1,
      Math.round((audio.currentTime || 0) * 1000),
      Math.round((audio.duration || 0) * 1000),
      lrc);
  } catch (err) { /* 忽略 */ }
}
/* 播放中每秒推一次（锁屏进度条连续走），暂停时 4 秒一次保元数据 */
setInterval(() => { if (!audio.paused) pushNative(); }, 1000);
setInterval(pushNative, 4000);
['play', 'pause', 'loadedmetadata', 'seeked', 'ended'].forEach((ev) => audio.addEventListener(ev, pushNative));
audio.addEventListener('play', () => mlog('开始播放'));
audio.addEventListener('pause', () => { if (currentId) mlog('暂停'); });
audio.addEventListener('error', () => {
  if (currentId) mlog('播放器报错 code=' + (audio.error ? audio.error.code : '?'));
});
audio.addEventListener('stalled', () => { if (currentId) mlog('缓冲中断'); });

/* ---------------- 免责声明：首次启动弹一次，本地记标记 ---------------- */
const DISKEY = 'st_disclaimer_171';
function showDisclaimer() {
  const box = $('#disclaim');
  if (box) box.hidden = false;
}
(function initDisclaimer() {
  let seen = '';
  try { seen = localStorage.getItem(DISKEY) || ''; } catch (e) {}
  if (seen) return;
  const t = setTimeout(showDisclaimer, 600);
  window.__dcTimer = t;
})();
if ($('#dcOk')) {
  $('#dcOk').onclick = () => {
    try { localStorage.setItem(DISKEY, '1'); } catch (e) {}
    const box = $('#disclaim');
    if (box) box.hidden = true;
  };
}
if ($('#aboutBtn')) $('#aboutBtn').onclick = () => showDisclaimer();
if ($('#mlogClear')) $('#mlogClear').onclick = () => { mediaLog.length = 0; renderMediaLog(); };
renderMediaLog();

/* ---------------- 车机横屏模式：安卓端宽屏 + 横向比例才启用 ---------------- */
(function carMode() {
  if (!window.Native) return;
  function check() {
    const w = window.innerWidth;
    const h = window.innerHeight || 1;
    document.body.classList.toggle('car-mode', w >= 820 && w / h >= 1.6);
  }
  check();
  window.addEventListener('resize', check);
  window.addEventListener('orientationchange', () => setTimeout(check, 300));
})();

let playErrors = 0;
audio.addEventListener('playing', () => {
  playErrors = 0;
  const e = currentId ? entries.get(currentId) : null;
  if (e) $('#npArtist').textContent = (e.singers || '') + ' · ' + e.srcs[currentAlt].label;
});
audio.addEventListener('error', () => {
  if (!currentId) return;
  syncPlayIcon(false);
  const e = entries.get(currentId);
  if (e && currentAlt + 1 < e.srcs.length) {
    toast('这个源放不了，自动换源');
    playEntry(currentId, currentAlt + 1);
    return;
  }
  playErrors++;
  if (playErrors >= 4) { playErrors = 0; toast('连续几首都放不了，先按播放键重试'); return; }
  toast('这首放不了，跳下一首');
  setTimeout(() => step(1), 900);
});

function syncPlayIcon(playing) {
  const p = $('.ic-play'), q = $('.ic-pause');
  // 有没有 hidden 属性都要一起切，否则 [hidden]{display:none!important} 会把图标吃掉
  if (p) { p.hidden = playing; p.style.display = playing ? 'none' : 'block'; }
  if (q) { q.hidden = !playing; q.style.display = playing ? 'block' : 'none'; }
}

/* time + seek */
audio.addEventListener('loadedmetadata', () => { $('#durTime').textContent = fmt(audio.duration); });
audio.addEventListener('timeupdate', () => {
  const d = audio.duration || 0, c = audio.currentTime || 0;
  $('#curTime').textContent = fmt(c);
  const p = d ? (c / d) * 100 : 0;
  $('#seekFill').style.width = p + '%';
  $('#seekKnob').style.left = p + '%';
  syncLyric(c);
});
function fmt(s) { if (!isFinite(s)) return '0:00'; s = Math.floor(s); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`; }

dragControl($('#seekTrack'), (ratio) => { if (audio.duration) audio.currentTime = ratio * audio.duration; });
const volFill = $('#volFill');
audio.volume = 0.75;
dragControl($('#volTrack'), (ratio) => { audio.volume = ratio; volFill.style.width = (ratio * 100) + '%'; });

function dragControl(track, onSet) {
  const handle = (e) => {
    const rect = track.getBoundingClientRect();
    const x = (e.touches ? e.touches[0].clientX : e.clientX) - rect.left;
    onSet(Math.min(1, Math.max(0, x / rect.width)));
  };
  let dragging = false;
  const down = (e) => { dragging = true; handle(e); e.preventDefault(); };
  track.addEventListener('mousedown', down);
  track.addEventListener('touchstart', down, { passive: false });
  window.addEventListener('mousemove', (e) => dragging && handle(e));
  window.addEventListener('touchmove', (e) => dragging && handle(e), { passive: false });
  window.addEventListener('mouseup', () => dragging = false);
  window.addEventListener('touchend', () => dragging = false);
}

/* visualizer —— v1.8.8 播放控制栏内的全域律动背景 */
let vizStarted = false, vizGlow = 0;

function vizPalette() {
  const light = document.documentElement.dataset.theme === 'light';
  return light
    ? { a: 'rgba(223,82,124,', b: 'rgba(228,130,44,', dim: 0.95 }
    : { a: 'rgba(255,107,157,', b: 'rgba(255,180,107,', dim: 1 };
}

function drawViz() {
  const canvas = $('#vizBg');
  if (!canvas || vizStarted) return;
  vizStarted = true;
  const ctx = canvas.getContext('2d');
  const dpr = Math.min(window.devicePixelRatio || 1, 2);
  let W = 0, H = 0, bars = 0, vals = [], agc = [];

  function fit() {
    W = canvas.clientWidth || (canvas.parentElement ? canvas.parentElement.clientWidth : 0) || window.innerWidth;
    H = canvas.clientHeight || 88;
    if (W < 40 || H < 20) return;
    bars = Math.max(22, Math.min(96, Math.round(W / 20)));
    canvas.width = Math.round(W * dpr);
    canvas.height = Math.round(H * dpr);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    vals = new Array(bars).fill(0);
    agc = new Array(bars).fill(0.25);
  }
  fit();
  window.addEventListener('resize', fit);
  window.addEventListener('orientationchange', () => setTimeout(fit, 220));
  if (window.ResizeObserver) { try { new ResizeObserver(() => fit()).observe(canvas); } catch (e) {} }

  /* 对数分频：低频多给格子，高频靠自动增益也能动起来 */
  function binOf(i, bins) {
    const t = i / Math.max(1, bars - 1);
    return Math.min(bins - 1, Math.round(Math.pow(t, 1.9) * bins * 0.95));
  }

  function frame(now) {
    vizRAF = requestAnimationFrame(frame);
    if (!W || !H) { fit(); return; }
    const p = vizPalette();
    ctx.clearRect(0, 0, W, H);

    const live = analyser && !audio.paused;
    let data = null, bass = 0;
    if (live) {
      try { analyser.getByteFrequencyData(vizData); data = vizData; } catch (e) { data = null; }
    }
    const bins = data ? data.length : 64;

    /* 底噪 */
    const gl = ctx.createRadialGradient(W / 2, H + 20, 6, W / 2, H + 20, H * 2.2);
    let bassE = 0;
    for (let i = 0; i < Math.min(bars, 8); i++) bassE += (data ? data[binOf(i, bins)] / 255 : 0.1);
    bassE = data ? Math.min(1, bassE / 8 * 1.4) : 0.15;
    vizGlow += (bassE - vizGlow) * 0.12;
    gl.addColorStop(0, p.a + (0.16 * vizGlow * p.dim).toFixed(3) + ')');
    gl.addColorStop(0.6, p.b + (0.05 * p.dim).toFixed(3) + ')');
    gl.addColorStop(1, 'rgba(0,0,0,0)');
    ctx.fillStyle = gl;
    ctx.fillRect(0, 0, W, H);

    const gap = W / bars;
    const bw = Math.max(2, gap * 0.4);
    const grad = ctx.createLinearGradient(0, H, 0, 0);
    grad.addColorStop(0, p.a + (0.92 * p.dim).toFixed(2) + ')');
    grad.addColorStop(0.45, p.b + (0.62 * p.dim).toFixed(2) + ')');
    grad.addColorStop(1, p.b + (0.18 * p.dim).toFixed(2) + ')');
    ctx.fillStyle = grad;

    for (let i = 0; i < bars; i++) {
      let target;
      if (data) {
        const idx = binOf(i, bins);
        const tilt = 0.8 + 1.5 * (i / Math.max(1, bars - 1));
        const raw = Math.min(1, Math.max(data[idx], data[Math.min(bins - 1, idx + 1)] * 0.9) / 255 * tilt);
        /* 每根柱子自己的自动增益：整条控制栏从左到右都在动 */
        if (raw > agc[i]) agc[i] = raw; else agc[i] = Math.max(0.18, agc[i] * 0.9992);
        const norm = Math.min(1, raw / agc[i]);
        target = raw < 0.035 ? 0 : Math.pow(norm, 1.15) * (0.5 + 0.5 * Math.sqrt(raw));
      } else {
        target = 0.05 + 0.045 * (0.5 + 0.5 * Math.sin(now / 900 - i * 0.55));
      }
      vals[i] += (target - vals[i]) * (target > vals[i] ? 0.6 : 0.12);
      if (vals[i] < 0) vals[i] = 0;
      /* v2.0.0：柱子最高只到播放条高度的一半，不遮挡歌名 / 歌手 / 歌词 */
      const h = Math.max(2, vals[i] * (H * 0.5 - 2));
      const x = i * gap + (gap - bw) / 2;
      roundRect(ctx, x, H - h, bw, h, Math.min(bw / 2, h / 2, 2.5));
      ctx.fill();
    }

    /* 上沿一条细光，和播放条的边框贴合 */
    const line = ctx.createLinearGradient(0, 0, W, 0);
    line.addColorStop(0, p.a + '0)');
    line.addColorStop(0.5, p.a + (0.30 * p.dim).toFixed(2) + ')');
    line.addColorStop(1, p.b + '0)');
    ctx.fillStyle = line;
    ctx.fillRect(0, H - 1, W, 1);
  }
  requestAnimationFrame(frame);
}
function roundRect(ctx, x, y, w, h, r) {
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.arcTo(x + w, y, x + w, y + h, r);
  ctx.arcTo(x + w, y + h, x, y + h, r);
  ctx.arcTo(x, y + h, x, y, r);
  ctx.arcTo(x, y, x + w, y, r);
  ctx.closePath();
}

/* ------------------------------------------------------------------ */
/* 歌词                                                                */
/* ------------------------------------------------------------------ */
let lyricLines = [];
let lyricActive = -1;
let npLyricText = '';

/* v1.8.0 播放条右侧单行歌词：只有换句才动，超宽匀速滚一遍就停 */
function setNpLyric(text) {
  const box = $('#npLyric'), inn = $('#npLyricIn');
  if (!box || !inn) return;
  const t = text || '';
  if (t === npLyricText) return;
  npLyricText = t;
  inn.classList.remove('scroll');
  inn.style.transform = 'translateX(0)';
  inn.textContent = t;
  if (!t) { inn.classList.remove('show'); return; }
  inn.classList.add('show');
  requestAnimationFrame(() => {
    const over = inn.scrollWidth - box.clientWidth + 4;
    if (over > 6) {
      inn.style.setProperty('--lrc-x', `-${over}px`);
      inn.style.setProperty('--lrc-dur', Math.min(18, Math.max(5, over / 24)).toFixed(1) + 's');
      inn.classList.add('scroll');
    }
  });
  if (t) { try { pushNative(); } catch (e) {} }   // 换句就推一次，通知栏歌词跟着变
}

async function loadLyrics(token) {
  lyricLines = []; lyricActive = -1;
  setNpLyric('');
  const scroll = $('#lyricsScroll');
  scroll.innerHTML = '<div class="empty">加载歌词…</div>';
  try {
    const { lyric } = await fetch(`/api/lyric/${token}`).then(r => r.json());
    lyricLines = parseLRC(lyric);
    if (!lyricLines.length) { scroll.innerHTML = '<div class="empty">暂无歌词</div>'; return; }
    scroll.innerHTML = '';
    lyricLines.forEach((l, i) => {
      const d = document.createElement('div');
      d.className = 'lr'; d.dataset.i = i; d.textContent = l.text;
      d.onclick = () => { if (audio.duration) audio.currentTime = l.t; };
      scroll.appendChild(d);
    });
  } catch { scroll.innerHTML = '<div class="empty">暂无歌词</div>'; }
}
function parseLRC(text) {
  if (!text) return [];
  const out = [];
  for (const line of text.split('\n')) {
    const times = [...line.matchAll(/\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\]/g)];
    const content = line.replace(/\[[^\]]*\]/g, '').trim();
    if (!content) continue;
    for (const m of times) {
      const t = (+m[1]) * 60 + (+m[2]) + (m[3] ? (+('0.' + m[3])) : 0);
      out.push({ t, text: content });
    }
  }
  return out.sort((a, b) => a.t - b.t);
}
function syncLyric(c) {
  if (!lyricLines.length) return;
  let idx = -1;
  for (let i = 0; i < lyricLines.length; i++) { if (lyricLines[i].t <= c + 0.2) idx = i; else break; }
  if (idx === lyricActive) return;
  lyricActive = idx;
  setNpLyric(idx >= 0 && lyricLines[idx] ? lyricLines[idx].text : '');
  const scroll = $('#lyricsScroll');
  scroll.querySelectorAll('.lr.active').forEach(e => e.classList.remove('active'));
  const el = scroll.querySelector(`.lr[data-i="${idx}"]`);
  if (el) {
    el.classList.add('active');
    if ($('#lyricsPanel').classList.contains('open')) {
      const top = el.offsetTop - scroll.clientHeight / 2 + el.clientHeight / 2;
      scroll.scrollTo({ top, behavior: 'smooth' });
    }
  }
}
/* v1.8.0：歌词入口挪到封面，播放列表放到右侧按钮 */
function toggleLyrics(force) {
  const p = $('#lyricsPanel');
  if (!p) return;
  const open = (force === undefined) ? !p.classList.contains('open') : !!force;
  p.classList.toggle('open', open);
  if (open) { $('#dlDrawer').classList.remove('open'); closeQueue(); }
}
$('#npCover').onclick = () => { if (currentId) toggleLyrics(); };
$('#lyricsClose').onclick = () => toggleLyrics(false);

/* ---------------- 播放列表面板 ---------------- */
function renderQueue() {
  const ul = $('#qList');
  if (!ul) return;
  // 「我喜欢」的条目可能还没解析过，用收藏里的歌名/歌手先顶上
  const meta = (id) => entries.get(id) || (id.indexOf('f:') === 0 ? favs.find(f => 'f:' + f.k === id) : null);
  const ids = queue.filter((id) => !!meta(id));
  const cnt = $('#qCount');
  if (cnt) cnt.textContent = ids.length ? ` · ${ids.length} 首` : '';
  ul.innerHTML = '';
  if (!ids.length) {
    ul.innerHTML = '<li class="q-empty">列表是空的，点一首歌就开始</li>';
    return;
  }
  ids.forEach((id, i) => {
    const e = meta(id);
    if (!e) return;
    const li = document.createElement('li');
    li.className = 'q-row' + (id === currentId ? ' now' : '');
    li.innerHTML = `<span class="q-i">${i + 1}</span>
      <div class="q-t"><div class="q-n">${esc(e.title || '')}</div>
      <div class="q-s">${esc(e.singers || '')}</div></div>
      <button class="q-del" title="移出列表">×</button>`;
    li.onclick = () => { playEntry(id, 0); renderQueue(); };
    li.querySelector('.q-del').onclick = (ev) => {
      ev.stopPropagation();
      const k = queue.indexOf(id);
      if (k >= 0) queue.splice(k, 1);
      renderQueue();
    };
    ul.appendChild(li);
  });
}
function openQueue() { renderQueue(); $('#queueSheet').hidden = false; $('#queueBtn').classList.add('on'); $('#queueBtnR').classList.add('on'); }
function closeQueue() { $('#queueSheet').hidden = true; $('#queueBtn').classList.remove('on'); $('#queueBtnR').classList.remove('on'); }
function toggleQueue() { if ($('#queueSheet').hidden) openQueue(); else closeQueue(); }
$('#queueBtn').onclick = toggleQueue;
$('#queueBtnR').onclick = toggleQueue;
$('#qClose').onclick = closeQueue;

/* ------------------------------------------------------------------ */
/* 下载                                                                */
/* ------------------------------------------------------------------ */
let dlCount = 0;
const fab = document.createElement('button');
fab.className = 'dl-fab'; fab.title = '下载列表';
fab.innerHTML = `${ICON_DL}<span class="badge">0</span>`;
fab.onclick = () => { $('#dlDrawer').classList.toggle('open'); $('#lyricsPanel').classList.remove('open'); };
document.body.appendChild(fab);
$('#dlClose').onclick = () => $('#dlDrawer').classList.remove('open');

async function startDownload(id, btn) {
  const e = entries.get(id);
  if (!e) return;
  const token = e.srcs[0].token;
  if (btn) btn.classList.add('busy');
  try {
    const res = await fetch('/api/download', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ token })
    }).then(r => r.json());
    if (res.error) { toast(res.error); if (btn) btn.classList.remove('busy'); return; }
    const item = addDlItem(e);
    trackDownload(res.download_id, item, btn);
  } catch {
    toast('下载启动失败'); if (btn) btn.classList.remove('busy');
  }
}

function addDlItem(e) {
  const list = $('#dlList');
  const empty = list.querySelector('.dl-empty'); if (empty) empty.remove();
  const li = document.createElement('li');
  li.className = 'dl-item';
  li.innerHTML = `
    <div class="dl-name">${esc(e.title)} · ${esc(e.singers)}</div>
    <div class="dl-bar"><i></i></div>
    <div class="dl-stat"><span class="prog">准备中…</span><span class="s"></span></div>`;
  list.prepend(li);
  dlCount++; fab.classList.add('has'); fab.querySelector('.badge').textContent = dlCount;
  return li;
}

function trackDownload(id, item, btn) {
  const es = new EventSource(`/api/download/${id}/progress`);
  es.addEventListener('progress', (ev) => {
    const d = JSON.parse(ev.data);
    const bar = item.querySelector('.dl-bar i');
    const prog = item.querySelector('.prog');
    const s = item.querySelector('.s');
    if (d.status === 'error') {
      item.classList.add('error'); prog.textContent = '失败';
      s.textContent = (d.message || '').slice(0, 24);
      es.close(); if (btn) btn.classList.remove('busy'); return;
    }
    const total = d.total || 0, done = d.downloaded || 0;
    const pct = total ? Math.min(100, done / total * 100) : 0;
    bar.style.width = (total ? pct : 8) + '%';
    prog.textContent = mb(done) + (total ? ' / ' + mb(total) : '');
    if (d.status === 'downloading' && d.speed) s.textContent = mb(d.speed) + '/s';
    if (d.status === 'done') {
      item.classList.add('done');
      bar.style.width = '100%';
      prog.textContent = mb(d.total || done);
      s.textContent = '完成';
      const a = document.createElement('a');
      a.className = 'dl-save'; a.href = `/api/file/${id}`; a.textContent = '↓ 保存到本地';
      a.setAttribute('download', '');
      item.appendChild(a);
      es.close(); if (btn) btn.classList.remove('busy');
      toast('下载完成：' + (d.name || ''));
    }
  });
  es.onerror = () => { es.close(); if (btn) btn.classList.remove('busy'); };
}
function mb(b) { return (b / 1048576).toFixed(1) + 'MB'; }

/* ------------------------------------------------------------------ */
/* misc                                                                */
/* ------------------------------------------------------------------ */
let toastTimer = null;
function toast(msg) {
  const el = $('#toast'); el.textContent = msg; el.classList.add('show');
  clearTimeout(toastTimer); toastTimer = setTimeout(() => el.classList.remove('show'), 2600);
}
document.addEventListener('keydown', (e) => {
  if (e.target.tagName === 'INPUT') return;
  if (e.code === 'Space') { e.preventDefault(); $('#playBtn').click(); }
  if (e.code === 'ArrowRight' && e.altKey) step(1);
  if (e.code === 'ArrowLeft' && e.altKey) step(-1);
  if (e.code === 'Escape') showHomeView();
});

loadSources();
loadHome();
drawViz();