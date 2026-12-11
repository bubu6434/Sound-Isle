# 声屿 · Sound Isle

**一个把「六源聚合搜索」做成能天天用的播放器。**
桌面（Windows）和安卓都有，界面同一套，不用登录、不用会员，打开就能听。

**A multi-source music player that actually feels like a player.**
Available on Windows and Android with one shared interface. No account, no subscription — just open and play.

作者 Author：**bubu6434**　｜　当前版本 Version：**v2.0.7**　｜　许可 License：**非商用 Noncommercial**

![声屿界面 / Sound Isle](desktop/docs/界面预览.png)

---

## ⚠️ 声明 / Disclaimer

**中文**

1. 本项目**仅供学习交流**，**禁止任何形式的商业用途**——不许卖、不许装进收费产品、不许拿去做付费服务。
2. 仓库里**没有任何音乐文件**。歌名、歌手、封面、播放地址全部在运行时从公开网络接口实时获取，**不存储、不打包、不分发**。
3. 音乐版权归各音乐平台及权利人所有。请支持正版；要离线收藏付费歌曲，请自行在对应平台开通会员。
4. **如有侵权，请联系微信 `bubbly_Zone`，核实后立即删除相关代码或整个仓库**，不设前置条件。
5. 各平台接口随时可能变，失效属正常现象；使用本软件产生的一切后果由使用者自行承担。

**English**

1. This project is **for learning and personal use only**. **Any commercial use is prohibited.**
2. **No music files are hosted here.** Titles, artists, covers and stream URLs are queried from public
   endpoints at runtime — nothing is stored, bundled or redistributed.
3. All music rights belong to the respective platforms and copyright holders. Please support the
   official releases.
4. **If anything here infringes your rights, contact me on WeChat `bubbly_Zone`; the related code or the
   whole repository will be removed immediately** after verification.
5. Endpoints change without notice; failures are expected. Use at your own risk.

---

## 它是什么 / What it is

一个本地运行的播放器：后端是一个小的 Python 服务（或安卓端的 Java 本地服务），
前端是一套自己写的单页界面，桌面用 WebView 装，安卓用 WebView 装，**两端共用同一份前端代码**。

A locally-run player: a small backend (Python on desktop, Java on Android), a hand-written single-page
frontend shared by both platforms, rendered inside a WebView.

| | 电脑端 Desktop | 安卓端 Android |
|---|---|---|
| 形态 | Python + pywebview（Windows 用 WebView2） | 原生 Java 壳 + 内嵌本地 HTTP 服务 |
| 安装 | Inno Setup 安装包，固定目录、自动接管旧版 | 直接装 APK（约 140 KB） |
| 搜索解析 | musicdl | 自己实现的六个源（Java） |
| 共用 | `index.html` / `app.js` / `style.css` 完全同一份 | 同左 |

## 功能 / Features

- **六源聚合搜索**：咪咕、酷我、网易云、QQ、千千、酷狗，同一首歌的不同来源合并成一行，播放失败自动换源
- **打开即听**：首页「猜你想听」，推荐池 125 位歌手 + 21 位外文歌手（外文约占 8%），不用搜也有歌
- **推荐是边搜边上屏的**：六个源并行跑，够 12 首就显示，不等最慢的那个；自动剔除伴奏 / 纯音乐，每屏 8~10 位歌手，避免翻来覆去就那两三个人
- **歌手歌单**：一屏 10 位歌手，30 秒自动换一批，每次保留约 45% 老面孔；点「换一批歌手」立刻换并重新计时
- **我喜欢**：红心收藏独立成页，按歌名 + 歌手 + 时长在本机记住，换机器不丢（数据在本机）
- **播放模式**：顺序 / 随机 / 单曲循环，状态会记住
- **歌词**：播放条右侧单行滚动，点封面看整页逐行歌词
- **律动可视化**：播放条内部的柱状律动，高度封顶不挡歌名和歌词
- **横屏 / 车机布局**：横屏自动重排——左「歌名 + 歌手 + 歌词」、中「播放控制 + 进度」、右「队列 + 模式」、最右音量；竖屏保持原样
- **系统级控制**：蓝牙耳机、车机按键的播放/暂停/上一首/下一首
- **深色 / 浅色**：桌面两档，安卓三档（多一个「跟随系统」）
- **下载**：单曲下载到本地，带进度

## 目录结构 / Layout

```
desktop/                    电脑端（Windows）
  app/app.py                后端：搜索、合并、封面代理、歌词、下载、推荐池
  app/static/               前端：index.html / app.js / style.css（真源）
  desktop_app.py            桌面壳（pywebview）
  build_exe.ps1             PyInstaller 打包（会把 app.py 同步成 soundtrack_app.py）
  installer/安装包.iss       Inno Setup 安装脚本（自动接管旧版、迁移收藏）
  使用说明.txt               给使用者看的说明书

android/                    安卓端
  src/java/com/soundtrack/app/
    MainActivity.java       壳：WebView、JS 桥、下载、系统深浅色
    WebServer.java          本地 HTTP 服务：首页 / 搜索 / 歌单 / 封面 / 代理
    MediaPlaybackService.java  前台服务、媒体通知、锁屏控制
    *Source.java            六个音乐源的 Java 实现
  src/assets/               前端（与 desktop/app/static 同一份）
  build_apk.ps1             不用 Gradle 的七步打包：aapt2 → javac → d8 → zipalign → apksigner
```

## 自己跑起来 / Build it yourself

**电脑端**

```bash
pip install flask musicdl requests pywebview
cd desktop/app && python app.py      # 打开 http://127.0.0.1:5000 就是完整界面
```

要打成 exe 和安装包：装 PyInstaller 与 Inno Setup 6，改掉 `build_exe.ps1`、`installer/安装包.iss`
里的本机路径，然后依次跑脚本即可。

**安卓端**

装 JDK 17 和 Android SDK build-tools 34，改 `build_apk.ps1` 里的 `$ROOT`、`$SDK`、`$JDK`，
自行生成一个签名（**不要用别人仓库里的密钥**）：

```bash
keytool -genkeypair -v -keystore my.jks -alias soundtrack -keyalg RSA -keysize 2048 -validity 10000
```

然后运行 `build_apk.ps1`。

## 我做了什么 / What I built on top of the upstream

**源项目 / Upstream**：[musicdl](https://github.com/CharlesPikachu/musicdl)（作者 CharlesPikachu，MIT）
—— 一个纯 Python 写的轻量音乐下载库，提供 QQ、酷我、酷狗、咪咕、千千、网易云等平台的**搜索与下载接口**。
它本身是库 / 命令行的形态，没有界面。

**在这个基础上做的（本项目原创部分）**：

1. **把库变成播放器**：Flask 后端 + 手写单页前端 + pywebview 桌面壳，做成能日常用的完整播放器
2. **六源聚合与合并**：多源同时搜，同曲合并成一行，按音质与文件大小排序，播放失败自动换源
3. **首页推荐系统**：自建 125 位歌手 + 21 位外文歌手的推荐池，按口味混入外文、按剩余量补货；
   六个源并行拉取、结果边到边写进池子，够数就上屏，不等最慢的那个源
4. **推荐内容清洗**：按标题关键词剔除伴奏、纯音乐、钢琴版、消音、instrumental 等版本
   （`has_lyric` 字段对伴奏版也返回 True，只能靠标题判断）；搜索不受影响，仍然什么都能搜到
5. **歌手歌单的「换一批」算法**：以当前屏为基准保留约 45% 老面孔、其余换新，30 秒自动轮换 + 手动点击重置计时
6. **「我喜欢」**：本地收藏 + 后端按歌名/歌手/时长重新解析可用音源，做到「收藏不依赖某个源的临时链接」
7. **播放条与视觉效果**：柱状律动可视化（高度封顶不遮信息）、逐行歌词、播放队列
8. **横屏 / 车机布局**：横屏状态下把队列与播放模式挪到控制区右侧，左侧留给歌名与歌词
9. **Windows 安装器**：Inno Setup 实现固定安装目录、自动卸载历史版本、迁移 WebView 数据保住收藏
10. **安卓端从零搭起**：不用 Gradle 的七步构建链（aapt2 → javac → d8 → zipalign → apksigner）、
   Java 侧本地 HTTP 服务、六个源的 Java 适配、前台服务 + 媒体通知 + 锁屏控制
11. **两端共用一套前端**：同一份 `app.js` 同时服务电脑和手机，接口约定保持一致

## 更新记录 / Changelog

**v2.0.7**（2026-12）
- 修复 2.0.6 首页只显示两首歌：2.0.5 起后端改成"边到边写"，第一轮非空响应可能只有两三首，
  而前端"有卡就停止轮询"，于是界面永远停在两三首。现在卡数不足 12 张会继续补，补够或后端收工才停。

**v2.0.6**（2026-12）
- 推荐池剔除伴奏 / 纯音乐 / 钢琴版 / 消音等版本（按标题关键词，`has_lyric` 不可靠）
- 每位歌手只取 2 首、首轮 8 位歌手，一屏 8~10 位歌手，不再是两三个人刷屏

**v2.0.5**（2026-12）
- 六个源并行拉取，结果边到边写进推荐池，够数就上屏；首屏 22 秒 → 11 秒左右
- 慢源超时收紧到 15 秒，不再被单个源拖死

**v2.0.4**（2026-12）
- 「换一批推荐」与「换一批歌手」彻底拆开，互不影响
- 安卓端补上 `/api/playlists`，两端接口对齐

**v2.0.3**（2026-12）
- 歌手歌单 30 秒自动轮换，保留率调到约 45%，点「换一批歌手」立刻换并重新计时

**v2.0.2**（2026-12）
- 横屏 / 车机布局重排；歌手歌单「换一批」
- 安装包自动接管旧版本

**v2.0.0**（2026-12）
- 「我喜欢」独立成页；播放模式（顺序 / 随机 / 单曲循环）
- 律动柱封顶，不再遮挡歌名与歌词
## 已知限制 / Known limitations

- 各平台接口加密与参数会变，某个源失效属于正常情况，需要跟着更新解析逻辑。
- 安卓端「跟随系统」深浅色读的是系统 `uiMode`，不是 WebView 的 `prefers-color-scheme`。
- 电脑端安装包只做了 Windows 版；macOS / Linux 需要自己改打包脚本。

## 联系 / Contact

- 作者：**bubu6434**
- 微信 WeChat：**bubbly_Zone**（有 bug、有建议、有侵权问题都可以找我，注明来意）

## 许可 / License

- 源自 musicdl 的部分：**MIT**，版权归 CharlesPikachu —— 见 [`LICENSES/musicdl-MIT.txt`](LICENSES/musicdl-MIT.txt)
- 本项目新增部分：**PolyForm Noncommercial License 1.0.0**，**仅限非商业用途** —— 见 [`LICENSE`](LICENSE)
- 详细说明见 [`NOTICE.md`](NOTICE.md)