# 声屿 · Sound Isle（电脑端 desktop）

一个用 Python + WebView 做的桌面音乐播放器。搜歌、试听、下载，六个国内音乐源一起搜，
同一首歌的不同来源自动合并成一行，点一下就能放。

作者：**bubu6434**
当前版本：**v2.0.4**

![界面预览](docs/界面预览.png)

## 功能

- 六源聚合搜索：咪咕、酷我、网易云、QQ、千千、酷狗
- 同曲多源合并：一首歌只显示一行，播放失败自动换源
- 首页「猜你想听」：打开即听，点「换一批推荐」换一屏（不会动下面的歌手歌单）
- 歌手歌单：30 秒自动换一批，每次保留约 45% 老面孔；点「换一批歌手」立刻换并重新计时
- 「我喜欢」独立页：红心收藏，按歌名 + 歌手 + 时长在本机记住
- 播放模式：顺序 / 随机 / 单曲循环
- 播放条左右分栏：左边歌名+歌手，右边单行滚动歌词；柱状律动封顶在控制栏内
- 横屏 / 车机自动重排：左信息与歌词、中播放控制、右队列与模式、最右音量
- 点封面看整页歌词，点列表按钮看播放队列
- 深色 / 浅色主题，选择会记住
- 蓝牙耳机、车机按键控制（播放/暂停/上一首/下一首）
- 播放列表、下载、关注歌手与关键词

## 目录结构

```
app/
  app.py              后端 Flask 服务（搜索、封面代理、歌词、下载、推荐池）——唯一真源
  soundtrack_app.py   打包时由 build_exe.ps1 从 app.py 自动同步，不要手动改
  static/             前端页面（index.html / app.js / style.css）
desktop_app.py        桌面壳（pywebview）
build_exe.ps1         PyInstaller 打包脚本
installer/            Inno Setup 安装包配置
使用说明.txt           给使用者看的说明书
docs/                 截图
```

## 自己构建

1. 准备 Python 3.12，装依赖：

```
pip install flask pyinstaller pywebview musicdl
```

2. 运行打包脚本（脚本里的路径改成你自己的）：

```
powershell -ExecutionPolicy Bypass -File build_exe.ps1
```

产物在 `dist\声屿 vX\`。

3. 装 Inno Setup 6，编译 `installer\安装包.iss` 得到安装包。

开发时可以直接跑后端看页面：

```
cd app
python app.py
```

默认监听 `127.0.0.1:5000`，桌面壳就是打开这个地址。

## 说明

- 本项目仅供个人学习与研究使用，不存储、不分发音乐文件。
- 歌曲检索能力来自开源项目 [musicdl](https://github.com/CharlesPikachu/musicdl)（作者 CharlesPikachu），
  该项目为 **MIT** 许可，全文见 [`../LICENSES/musicdl-MIT.txt`](../LICENSES/musicdl-MIT.txt)。
- 本项目新增部分声明为 **PolyForm Noncommercial License 1.0.0**（见 [`../LICENSE`](../LICENSE)），**不可用于商业用途**。
- 各音乐平台接口随时可能变化，接口失效属正常现象，需自行更新对应解析逻辑。
- 有 bug 或侵权问题，联系微信 **bubbly_Zone**。