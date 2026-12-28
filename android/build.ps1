#Requires -Version 5.1
<#
.SYNOPSIS
    MvpBrowser APK forditas + telepites (Gradle nelkul: cargo-ndk + aapt2 + javac + d8 + apksigner).

.PARAMETER SkipRust
    Kihagyja a Rust mag ujraforditasat (ha a .so mar friss).

.PARAMETER Install
    Sikeres forditas utan telepiti es elinditja az APK-t egy csatlakoztatott eszkozre.

.PARAMETER Serial
    Celszeriaszam (pl. IJ5XGELZ7H6DLREY). Ha ures, az elso online eszkozt hasznalja.
#>
param(
    [switch]$SkipRust,
    [switch]$Install,
    [string]$Serial = ""
)

$ErrorActionPreference = "Stop"

$androidDir = $PSScriptRoot
$root = Split-Path -Parent $androidDir
$build = Join-Path $androidDir "build"
$dist = Join-Path $root "dist"
$jniLibs = Join-Path $build "jniLibs"
$apkOut = Join-Path $dist "mvpbrowser.apk"
$keystore = Join-Path $androidDir "debug.keystore"

function Find-Sdk {
    $candidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA "Android\Sdk"))
    foreach ($c in $candidates) {
        if ($c -and (Test-Path (Join-Path $c "build-tools"))) { return $c }
    }
    throw "Nem talalom az Android SDK-t. Allitsd be az ANDROID_HOME-ot."
}

function Invoke-Checked([string]$exe, [string[]]$arguments) {
    & $exe @arguments
    if ($LASTEXITCODE -ne 0) {
        throw "Sikertelen parancs ($LASTEXITCODE): $exe $($arguments -join ' ')"
    }
}

$sdk = Find-Sdk
$ndk = if ($env:ANDROID_NDK_HOME) { $env:ANDROID_NDK_HOME } else {
    Get-ChildItem (Join-Path $sdk "ndk") -Directory | Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $ndk -or -not (Test-Path $ndk)) { throw "Nem talalom az Android NDK-t a $sdk\ndk alatt." }

$buildTools = Get-ChildItem (Join-Path $sdk "build-tools") -Directory | Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
$platforms = @(Get-ChildItem (Join-Path $sdk "platforms") -Directory | Where-Object { $_.Name -match '^android-\d+$' } | Sort-Object { [int]($_.Name -replace 'android-', '') } -Descending)
$platform = ($platforms | Where-Object { $_.Name -eq "android-34" } | Select-Object -First 1)
if (-not $platform) { $platform = $platforms[0] }
$androidJar = Join-Path $platform.FullName "android.jar"

$javaHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { (Split-Path -Parent (Split-Path -Parent (Get-Command java).Source)) }
$javac = Join-Path $javaHome "bin\javac.exe"
$keytool = Join-Path $javaHome "bin\keytool.exe"

Write-Host "SDK:        $sdk"
Write-Host "NDK:        $ndk"
Write-Host "Build-tools:$buildTools"
Write-Host "Platform:   $($platform.Name)"
Write-Host "Java:       $javaHome"

New-Item -ItemType Directory -Force $build, $dist, $jniLibs | Out-Null

# 1) Rust mag (armv7, mert a Redmi 9C 32 bites Android 11-et futtat)
if (-not $SkipRust) {
    Write-Host "`n[1/7] Rust mag forditasa (armeabi-v7a, release)..."
    $oldNdk = $env:ANDROID_NDK_HOME
    $oldSdk = $env:ANDROID_HOME
    try {
        $env:ANDROID_NDK_HOME = $ndk
        $env:ANDROID_HOME = $sdk
        Push-Location $root
        try {
            Invoke-Checked "cargo" @("ndk", "-t", "armeabi-v7a", "-o", $jniLibs, "build", "--release")
        } finally {
            Pop-Location
        }
    } finally {
        $env:ANDROID_NDK_HOME = $oldNdk
        $env:ANDROID_HOME = $oldSdk
    }
}
$soFile = Join-Path $jniLibs "armeabi-v7a\libbrowser_core.so"
if (-not (Test-Path $soFile)) { throw "Hianyzik a natív konyvtar: $soFile" }
Write-Host ("      libbrowser_core.so: {0:N0} bajt" -f (Get-Item $soFile).Length)

# 2) Erőforrások forditasa
Write-Host "`n[2/7] aapt2 compile (res/)..."
$resZip = Join-Path $build "res.zip"
Invoke-Checked (Join-Path $buildTools "aapt2.exe") @("compile", "--dir", (Join-Path $androidDir "res"), "-o", $resZip)

# 3) APK alap + R.java
Write-Host "`n[3/7] aapt2 link (manifest + res)..."
$baseApk = Join-Path $build "base.apk"
$genDir = Join-Path $build "gen"
if (Test-Path $genDir) { Remove-Item -Recurse -Force $genDir }
Invoke-Checked (Join-Path $buildTools "aapt2.exe") @(
    "link", "-o", $baseApk,
    "-I", $androidJar,
    "--manifest", (Join-Path $androidDir "AndroidManifest.xml"),
    "-R", $resZip,
    "--java", $genDir,
    "--auto-add-overlay",
    "--min-sdk-version", "30",
    "--target-sdk-version", "34"
)

# 4) Java forditasa
Write-Host "`n[4/7] javac..."
$classesDir = Join-Path $build "classes"
if (Test-Path $classesDir) { Remove-Item -Recurse -Force $classesDir }
New-Item -ItemType Directory -Force $classesDir | Out-Null
$javaSources = @(Get-ChildItem -Recurse -File -Filter "*.java" (Join-Path $androidDir "java"), $genDir | ForEach-Object { $_.FullName })
# Megjegyzes: --release 8 kell (nem -bootclasspath android.jar), mert a lambda-k
# forditashoz a javac-nak kell a JDK java.lang.invoke.LambdaMetafactory-ja,
# amit az android.jar nem tartalmaz. Az Android API-kat a classpath-rol latja.
Invoke-Checked $javac (@(
    "-encoding", "UTF-8", "--release", "8", "-Xlint:-options", "-nowarn",
    "-classpath", $androidJar,
    "-d", $classesDir
) + $javaSources)

# 5) DEX
Write-Host "`n[5/7] d8 (classes.dex)..."
$dexDir = Join-Path $build "dex"
if (Test-Path $dexDir) { Remove-Item -Recurse -Force $dexDir }
New-Item -ItemType Directory -Force $dexDir | Out-Null
# A .class fajlokat elobb egy JAR-ba csomagoljuk: kulonben a sok belso osztaly
# miatt a d8 parancssora tullepne a Windows parancssor-hossz korlatjat.
$classesJar = Join-Path $build "classes.jar"
if (Test-Path $classesJar) { Remove-Item -Force $classesJar }
Invoke-Checked (Join-Path $javaHome "bin\jar.exe") @("cf", $classesJar, "-C", $classesDir, ".")
Invoke-Checked (Join-Path $buildTools "d8.bat") @(
    "--release", "--min-api", "30", "--lib", $androidJar, "--output", $dexDir, $classesJar
)

# 6) Csomagolas + igazitas + alairas
Write-Host "`n[6/7] APK osszeallitasa, zipalign, alairas..."
Add-Type -AssemblyName System.IO.Compression.FileSystem
$unsignedApk = Join-Path $build "unsigned.apk"
Copy-Item $baseApk $unsignedApk -Force
$zip = [System.IO.Compression.ZipFile]::Open($unsignedApk, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, (Join-Path $dexDir "classes.dex"), "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $soFile, "lib/armeabi-v7a/libbrowser_core.so", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
} finally {
    $zip.Dispose()
}

$alignedApk = Join-Path $build "aligned.apk"
Invoke-Checked (Join-Path $buildTools "zipalign.exe") @("-f", "-p", "4", $unsignedApk, $alignedApk)

if (-not (Test-Path $keystore)) {
    Write-Host "      debug.keystore letrehozasa..."
    Invoke-Checked $keytool @(
        "-genkeypair", "-keystore", $keystore, "-alias", "androiddebugkey",
        "-storepass", "android", "-keypass", "android",
        "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
        "-dname", "CN=MvpBrowser Debug,O=Freecode,C=HU"
    )
}

Invoke-Checked (Join-Path $buildTools "apksigner.bat") @(
    "sign", "--ks", $keystore, "--ks-pass", "pass:android", "--key-pass", "pass:android",
    "--out", $apkOut, $alignedApk
)
Invoke-Checked (Join-Path $buildTools "apksigner.bat") @("verify", $apkOut)
Write-Host ("      APK kesz: {0} ({1:N0} bajt)" -f $apkOut, (Get-Item $apkOut).Length)

# 7) Telepites (opcionalis)
if ($Install) {
    Write-Host "`n[7/7] Telepites adb-vel..."
    $adb = Join-Path $sdk "platform-tools\adb.exe"
    if (-not (Test-Path $adb)) { $adb = "adb" }

    if (-not $Serial) {
        $lines = & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\sdevice$" }
        if (-not $lines) { throw "Nincs csatlakoztatott (engedelyezett) Android eszkoz." }
        $Serial = ($lines[0] -split "\s+")[0]
    }
    Write-Host "      Eszkoz: $Serial"
    Invoke-Checked $adb @("-s", $Serial, "install", "-r", $apkOut)
    Invoke-Checked $adb @("-s", $Serial, "shell", "am", "start", "-n", "me.gabix.mvpbrowser/.BrowserActivity")
    Write-Host "      Telepitve es elinditva."
}
