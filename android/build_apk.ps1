# 重新打包 音乐播放器.apk（不走 Gradle）
$ErrorActionPreference = 'Stop'
$sdk = 'C:\android-build\sdk'
$bt = "$sdk\build-tools\34.0.0"
$plat = "$sdk\platforms\android-34\android.jar"
$jdk = 'C:\android-build\jdk'
$root = 'C:\android-build\src'
$out = 'D:\声屿\输出\apk'

$env:JAVA_HOME = $jdk
$env:PATH = "$jdk\bin;$bt;$env:PATH"

if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $out, "$out\gen", "$out\classes", "$out\dex" | Out-Null

Write-Host '[1/7] aapt2 compile'
& "$bt\aapt2.exe" compile --dir "$root\res" -o "$out\compiled.zip"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

Write-Host '[2/7] aapt2 link'
& "$bt\aapt2.exe" link -o "$out\base.apk" -I $plat --manifest "$root\AndroidManifest.xml" `
    -R "$out\compiled.zip" --java "$out\gen" -A "$root\assets" --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '[3/7] javac'
$srcs = @(Get-ChildItem "$root\java" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$gen = @(Get-ChildItem "$out\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
& "$jdk\bin\javac.exe" -encoding UTF-8 -nowarn -source 8 -target 8 -bootclasspath $plat -cp $plat `
    -d "$out\classes" @srcs @gen
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

Write-Host '[4/7] d8'
$classes = @(Get-ChildItem "$out\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName })
& "$bt\d8.bat" --min-api 24 --lib $plat --output "$out\dex" @classes
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Write-Host '[5/7] pack classes.dex'
Copy-Item "$out\base.apk" "$out\unsigned.apk" -Force
Push-Location "$out\dex"
& "$jdk\bin\jar.exe" uf "$out\unsigned.apk" classes.dex
Pop-Location
if ($LASTEXITCODE -ne 0) { throw 'jar uf failed' }

Write-Host '[6/7] zipalign'
& "$bt\zipalign.exe" -f 4 "$out\unsigned.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

Write-Host '[7/7] apksigner'
& "$bt\apksigner.bat" sign --ks 'C:\android-build\ks.jks' --ks-pass pass:android123 --key-pass pass:android123 `
    --ks-key-alias soundtrack --out "$out\音乐播放器.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

& "$bt\apksigner.bat" verify --print-certs "$out\音乐播放器.apk" | Select-Object -First 4
$f = Get-Item "$out\音乐播放器.apk"
Write-Host ("DONE  {0}  {1:N1} KB" -f $f.FullName, ($f.Length / 1KB))