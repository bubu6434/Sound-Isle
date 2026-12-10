# 声屿 · Sound Isle（安卓端 android）

同一个播放器的安卓版本。整套是**不依赖 Gradle** 的构建：aapt2 → javac → d8 → zipalign → apksigner，
只要一个 JDK 和 Android build-tools 就能出 APK，包体只有 140KB 左右（页面和逻辑都在本地服务里）。

作者：**bubu6434**
当前版本：**v2.0.4**（versionCode 26）

<img src="docs/icon.png" width="120" alt="icon">

## 它是怎么工作的

App 内嵌一个极简 HTTP 服务（`WebServer.java`），把 `assets/` 里的页面跑在 WebView 里，
搜索和解析由 Java 侧的六个源实现（咪咕、酷我、网易云、QQ、千千、酷狗）完成，
播放交给 WebView 的 `<audio>`，媒体通知/锁屏控制交给前台服务 `MediaPlaybackService`。

前端和电脑端是**同一份代码**，所以两边的接口约定（`/api/home`、`/api/playlists`、`/api/search` …）
必须保持一致。

## 目录结构

```
src/
  AndroidManifest.xml
  java/com/soundtrack/app/
    MainActivity.java          壳：WebView、JS 桥、下载、系统深浅色
    WebServer.java             本地 HTTP 服务（首页 / 歌手歌单 / 搜索 / 封面 / 代理）
    MediaPlaybackService.java  前台服务、媒体通知、锁屏控制
    MiguSource / KuwoSource / QQSource / NeteaseSource / QianqianSource / KugouSource.java
    Source / Track / Utils / Migu.java
  res/                         字符串、图标
  assets/                      前端页面（index.html / app.js / style.css）
build_apk.ps1                  七步打包脚本
docs/icon.png                  图标
```

## 自己构建

1. 装 JDK 17 和 Android SDK build-tools 34。
2. 把 `build_apk.ps1` 里的 `$ROOT`、`$SDK`、`$JDK`、签名路径改成你自己的。
3. 签名要自己生成一份（**不要用别人仓库里的密钥**）：

```
keytool -genkeypair -v -keystore my.jks -alias soundtrack -keyalg RSA -keysize 2048 -validity 10000
```

4. 签名口令**不要写进脚本**，用环境变量传（不传会提示你输入）：

```
$env:KS_PASS='你的口令'
```

5. 运行：

```
powershell -ExecutionPolicy Bypass -File build_apk.ps1
```

产物 `out\音乐播放器.apk`（安装后显示名是「声屿」）。

## 已知说明

- 安卓端「跟随系统」深浅色依赖 `Native.systemDark()` 读 `Configuration.uiMode`，
  因为 WebView 的 `prefers-color-scheme` 跟的是 App 主题而不是系统开关。
- 音频焦点完全交给 WebView，服务里不要再 `requestAudioFocus`，否则会出现「响一下就停」。
- 本项目仅供个人学习与研究使用，不存储、不分发音乐文件。
- 检索能力来自开源项目 [musicdl](https://github.com/CharlesPikachu/musicdl)（CharlesPikachu），
  该项目为 **MIT** 许可（见 [`../LICENSES/musicdl-MIT.txt`](../LICENSES/musicdl-MIT.txt)）；
  本项目新增部分声明为 **PolyForm Noncommercial License 1.0.0**（见 [`../LICENSE`](../LICENSE)），**不可商用**。
- 有 bug 或侵权问题，联系微信 **bubbly_Zone**。