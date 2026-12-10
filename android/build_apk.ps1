# 重新打包 音乐播放器.apk（不走 Gradle）
# 用法：先把下面 4 个路径改成你自己机器上的位置，再自己生成一份签名密钥（见 README）
$ErrorActionPreference = 'Stop'
$sdk  = "$env:USERPROFILE\android-build\sdk"
$bt   = "$sdk\build-tools\34.0.0"
$plat = "$sdk\platforms\android-34\android.jar"
$jdk  = "$env:USERPROFILE\android-build\jdk"
$root = "$PSScriptRoot\src"
$out  = "$PSScriptRoot\out"

# 签名：口令不要写进代码，用环境变量传，或者第一次运行时手动输入
$ks      = "$env:USERPROFILE\android-build\ks.jks"   # 你的密钥文件
$ksAlias = 'soundtrack'                              # 你的 alias
$ksPass  = $env:KS_PASS
if (-not $ksPass) { $ksPass = Read-Host -AsSecureString '请输入签名口令' | ForEach-Object { [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($_)) } }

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
& "$bt\apksigner.bat" sign --ks "$ks" --ks-pass "pass:$ksPass" --key-pass "pass:$ksPass" `
    --ks-key-alias $ksAlias --out "$out\音乐播放器.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

& "$bt\apksigner.bat" verify --print-certs "$out\音乐播放器.apk" | Select-Object -First 4
$f = Get-Item "$out\音乐播放器.apk"
Write-Host ("DONE  {0}  {1:N1} KB" -f $f.FullName, ($f.Length / 1KB))