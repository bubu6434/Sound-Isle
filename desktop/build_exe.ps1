# 打包桌面版 exe（onedir），源码在 C 盘，成品输出到 D:\声屿\输出\dist\声屿 v2.0.4\声屿 v2.0.4.exe
$ErrorActionPreference = 'Stop'
$root = "$env:USERPROFILE\musicdl-web"   # 改成你自己的源码目录
$py = "$root\python\python.exe"
$out = 'D:\声屿\输出\dist'

if (Test-Path $out) { Remove-Item $out -Recurse -Force }
Remove-Item "$root\build" -Recurse -Force -ErrorAction SilentlyContinue

# 2.0.4 起：后端只有一个真源 app.py，打包前自动同步成 soundtrack_app.py
# （之前两份文件各改各的，exe 里带的一直是旧后端，导致「换一批歌手」404）
Copy-Item "$root\app\app.py" "$root\app\soundtrack_app.py" -Force
Write-Host "synced app.py -> soundtrack_app.py"

& $py -m PyInstaller --noconfirm --clean --noupx --onedir --windowed `
  --name "声屿 v2.0.4" `
  --icon "$root\icon.ico" `
  --distpath $out --workpath "$root\build" --specpath "$root\build" `
  --add-data "$root\app\soundtrack_app.py;." `
  --add-data "$root\app\static;static" `
  --hidden-import flask --hidden-import werkzeug --hidden-import jinja2 `
  --hidden-import itsdangerous --hidden-import blinker --hidden-import markupsafe `
  --hidden-import click --hidden-import requests `
  --collect-submodules musicdl `
  "$root\desktop_app.py"
if ($LASTEXITCODE -ne 0) { throw "pyinstaller failed ($LASTEXITCODE)" }

$exe = Join-Path $out '声屿 v2.0.4\声屿 v2.0.4.exe'
if (-not (Test-Path $exe)) { throw "exe not found: $exe" }
$size = (Get-ChildItem (Split-Path $exe) -Recurse -File | Measure-Object Length -Sum).Sum / 1MB
Write-Host ("DONE {0}  total {1:N1} MB" -f $exe, $size)