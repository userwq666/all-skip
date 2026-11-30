# 构建两个 APK（输出到 app/build/outputs/apk/debug 与 demo/build/outputs/apk/debug）
# 需要 JDK 21 与 Android SDK。SDK 路径优先取 ANDROID_HOME，其次 ANDROID_SDK_ROOT，
# 最后回退到 %LOCALAPPDATA%\Android\Sdk。
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
if (-not $env:ANDROID_HOME) {
    if ($env:ANDROID_SDK_ROOT) {
        $env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
    } elseif (Test-Path (Join-Path $env:LOCALAPPDATA 'Android\Sdk')) {
        $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
    }
}
if (-not $env:ANDROID_HOME) { throw '未找到 Android SDK：请设置 ANDROID_HOME' }
& (Join-Path $root 'gradlew.bat') --console=plain -p $root :app:assembleDebug :demo:assembleDebug
Write-Host "APK: $root\app\build\outputs\apk\debug\app-debug.apk"
Write-Host "宿主: $root\demo\build\outputs\apk\debug\demo-debug.apk"
