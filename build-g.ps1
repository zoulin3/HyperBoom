# HyperBoom Windows 构建脚本
#
#   .\build-g.ps1            出 release 包
#   .\build-g.ps1 debug      出 debug 包
#   .\build-g.ps1 test       跑单元测试
#   .\build-g.ps1 clean      清理构建产物
#
# 工具链路径从环境变量读；没设就用 PATH 上的 java / gradle。
# 想固定到某个安装位置，先设好下面四个变量再跑：
#
#   $env:HB_JAVA_HOME    = 'C:\path\to\jdk25'
#   $env:HB_ANDROID_HOME = 'C:\path\to\android-sdk'
#   $env:HB_GRADLE_HOME  = 'C:\path\to\gradle-cache'
#   $env:HB_GRADLE_BIN   = 'C:\path\to\gradle-9.7.1\bin'
#
# 都没设也行 —— 脚本会回落到仓库自带的 ./gradlew。
param(
    [ValidateSet('release', 'debug', 'test', 'clean')]
    [string]$Task = 'release'
)

$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

$javaHome   = if ($env:HB_JAVA_HOME)   { $env:HB_JAVA_HOME }   else { $env:JAVA_HOME }
$androidHome = if ($env:HB_ANDROID_HOME) { $env:HB_ANDROID_HOME } else { $env:ANDROID_HOME }
$gradleUserHome = if ($env:HB_GRADLE_HOME) { $env:HB_GRADLE_HOME } else { $env:GRADLE_USER_HOME }
$gradleBin  = $env:HB_GRADLE_BIN

if ($javaHome)    { $env:JAVA_HOME = $javaHome }
if ($androidHome) {
    $env:ANDROID_HOME = $androidHome
    $env:ANDROID_SDK_ROOT = $androidHome
}
if ($gradleUserHome) { $env:GRADLE_USER_HOME = $gradleUserHome }

if ($javaHome)    { $env:Path = "$javaHome\bin;" + $env:Path }
if ($androidHome) { $env:Path = "$androidHome\platform-tools;$env:Path" }

$gradleCmd = if ($gradleBin -and (Test-Path "$gradleBin\gradle.bat")) {
    "$gradleBin\gradle.bat"
} else {
    # 回落：仓库自带 wrapper
    ".\gradlew.bat"
}

$target = switch ($Task) {
    'release' { ':app:assembleRelease' }
    'debug'   { ':app:assembleDebug' }
    'test'    { ':app:testDebugUnitTest' }
    'clean'   { 'clean' }
}

Write-Host "==> gradle $target" -ForegroundColor Cyan
& $gradleCmd $target --console=plain
$code = $LASTEXITCODE

if ($code -eq 0 -and $Task -in @('release', 'debug')) {
    $apk = Get-ChildItem -Path 'app\build\outputs\apk' -Recurse -Filter '*.apk' -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match $Task } |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if ($apk) {
        Write-Host ("==> APK: {0}  ({1:N2} MB)" -f $apk.FullName, ($apk.Length / 1MB)) -ForegroundColor Green
    }
}

exit $code
