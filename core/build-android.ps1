# Cross-compiles `pairup-core` for Android ABIs (using Android NDK 28.2.13676358) and
# generates UniFFI Kotlin bindings into `android/app/src/main/kotlin`.
$ErrorActionPreference = 'Stop'

$ndk = Join-Path $env:LOCALAPPDATA 'Android\Sdk\ndk\28.2.13676358\toolchains\llvm\prebuilt\windows-x86_64\bin'
if (-not (Test-Path $ndk)) { throw "Android NDK not found at $ndk" }

$jniLibs = Join-Path $PSScriptRoot '..\android\app\src\main\jniLibs'
$targets = @(
  @{ Rust = 'aarch64-linux-android'; Abi = 'arm64-v8a'; Cc = "$ndk\aarch64-linux-android26-clang.cmd" },
  @{ Rust = 'armv7-linux-androideabi'; Abi = 'armeabi-v7a'; Cc = "$ndk\armv7a-linux-androideabi26-clang.cmd" },
  @{ Rust = 'x86_64-linux-android'; Abi = 'x86_64'; Cc = "$ndk\x86_64-linux-android26-clang.cmd" }
)

foreach ($t in $targets) {
  Write-Host "Building pairup-core for $($t.Rust)..."
  $envVar = "CC_" + ($t.Rust -replace '-', '_')
  Set-Item "env:$envVar" $t.Cc
  $arVar = "AR_" + ($t.Rust -replace '-', '_')
  Set-Item "env:$arVar" "$ndk\llvm-ar.exe"
  cargo build -p pairup-core --release --target $t.Rust
  if ($LASTEXITCODE) { throw "Failed building $($t.Rust)" }
  $dst = Join-Path $jniLibs $t.Abi
  New-Item -ItemType Directory -Force -Path $dst | Out-Null
  Copy-Item (Join-Path $PSScriptRoot "..\target\$($t.Rust)\release\libpairup_core.so") (Join-Path $dst 'libpairup_core.so') -Force
}

Write-Host "Done. Run uniffi-bindgen to refresh PairUpCore.kt if the Rust API changed."
