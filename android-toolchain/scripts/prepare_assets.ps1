# prepare_assets.ps1
# 再生成编辑器 APK 的内置资源（assets/bundled/）：
#   构建 android/app 的模板 APK → assets/bundled/template.apk
#   （libmicrozig.so 换成占位 stub：重打包时会被整体替换，省去 ~15 MB 体积）
#   游戏项目复用这个 APK 里的 SDLActivity 与 SDL 库。
#
# 用法（在仓库根目录执行）：
#   powershell -ExecutionPolicy Bypass -File android-toolchain/scripts/prepare_assets.ps1

param(
    [string]$RepoRoot = (Resolve-Path "$PSScriptRoot/../..").Path
)

$ErrorActionPreference = "Stop"

$androidApp   = Join-Path $RepoRoot "android/app"
$templateSrc  = Join-Path $androidApp "build/outputs/apk/debug/app-debug.apk"
$bundledDir   = Join-Path $RepoRoot "android-editor/app/src/main/assets/bundled"
$templateDst  = Join-Path $bundledDir "template.apk"
$realSo       = Join-Path $androidApp "libs/arm64-v8a/libmicrozig.so"
$stubSo       = Join-Path $env:TEMP "libmicrozig_stub.so"
$stubZig      = Join-Path $env:TEMP "microzig_stub.zig"

# [1/2] 占位 stub 换入 → 构建模板 APK → 还原真 .so
Write-Host "[1/2] 构建模板 APK（libmicrozig.so 用占位 stub）..."
Set-Content -Path $stubZig -Encoding UTF8 -Value '// 占位 stub：模板里的 libmicrozig.so 重打包时会被整体替换。','pub fn noop() void {}'
zig build-lib -dynamic -fstrip -O ReleaseSmall -target aarch64-linux-android --name microzig $stubZig -femit-bin=$stubSo
if (-not (Test-Path $stubSo)) { throw "stub 编译失败（需要主机 zig）" }

$backup = "$stubSo.real"
Copy-Item $realSo $backup -Force
Copy-Item $stubSo $realSo -Force
try {
    Push-Location $androidApp
    try { & .\gradlew.bat :app:assembleDebug } finally { Pop-Location }
} finally {
    Copy-Item $backup $realSo -Force
}
if (-not (Test-Path $templateSrc)) { throw "模板 APK 未生成：$templateSrc" }

# [2/2] 模板 APK → assets/bundled/template.apk
Write-Host "[2/2] 复制模板 APK → $templateDst"
New-Item -ItemType Directory -Path $bundledDir -Force | Out-Null
Copy-Item $templateSrc $templateDst -Force

Get-ChildItem -Recurse $bundledDir | Where-Object { -not $_.PSIsContainer } |
    ForEach-Object { "{0,12:N0}  {1}" -f $_.Length, $_.FullName.Substring($bundledDir.Length + 1) }
