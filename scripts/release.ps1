param(
    [switch]$RevealPassword,
    [switch]$CheckOnly,
    [switch]$PromptPassword,
    [switch]$Offline,
    [switch]$Emulator,
    [switch]$Archive,
    [switch]$WithMigration,
    [string]$SigningDirectory = (Join-Path $HOME "AnimeShelf-Signing")
)
$ErrorActionPreference = "Stop"
if ($RevealPassword -and ($PromptPassword -or $CheckOnly)) {
    throw "Use -RevealPassword only with a local Windows-protected password."
}
$project = Split-Path -Parent $PSScriptRoot
$keyFile = (Resolve-Path -LiteralPath (Join-Path $SigningDirectory "animeshelf.p12")).Path
$before = @{}
$secret = if ($PromptPassword) {
    Read-Host -Prompt "Signing password" -AsSecureString
} else {
    ConvertTo-SecureString ([IO.File]::ReadAllText((Join-Path $SigningDirectory "password.dpapi")))
}
try {
    $credential = [System.Net.NetworkCredential]::new("animeshelf", $secret)
    if ($RevealPassword) {
        Add-Type -AssemblyName System.Windows.Forms
        [void][System.Windows.Forms.MessageBox]::Show($credential.Password, "Save offline separately from animeshelf.p12")
        return
    }
    if ($CheckOnly) {
        $jdk = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java.exe' }
        $verifier = Join-Path $PSScriptRoot 'VerifyReleaseKey.java'
        $pins = Join-Path $project 'app\distribution-certificates.properties'
        $info = [Diagnostics.ProcessStartInfo]::new()
        $info.FileName = $jdk
        $info.Arguments = '"' + $verifier + '" "' + $keyFile + '" "' + $pins + '"'
        $info.UseShellExecute = $false
        $info.CreateNoWindow = $true
        $info.RedirectStandardInput = $true
        $child = [Diagnostics.Process]::Start($info)
        try {
            $child.StandardInput.WriteLine($credential.Password)
            $child.StandardInput.Close()
            $child.WaitForExit()
            if ($child.ExitCode -ne 0) { throw "Signing backup verification failed." }
        } finally {
            $child.Dispose()
        }
        return
    }
    $settings = @{
        ANIME_SHELF_KEYSTORE = $keyFile
        ANIME_SHELF_STORE_PASSWORD = $credential.Password
        ANIME_SHELF_KEY_PASSWORD = $credential.Password
        ANIME_SHELF_KEY_ALIAS = "animeshelf"
    }
    foreach ($varName in $settings.Keys) {
        $before[$varName] = [Environment]::GetEnvironmentVariable($varName, "Process")
        [Environment]::SetEnvironmentVariable($varName, $settings[$varName], "Process")
    }
    $arguments = @("-p", $project, "--no-daemon", "--no-configuration-cache", "--console=plain", "--no-parallel", "--max-workers=3")
    if ($Offline) { $arguments += "--offline" }
    if ($Emulator) { $arguments += "-PemulatorX86=true" }
    if ($WithMigration) {
        $arguments += "-PlegacyMigration=true"
        $arguments += if ($Archive) { ":app:archiveMigrationApk" } else { ":app:assembleMigration" }
    }
    $arguments += if ($Archive) { ":app:archiveReleaseApk" } else { ":app:assembleRelease" }
    & (Join-Path $project "gradlew.bat") @arguments
    if ($LASTEXITCODE -ne 0) { throw "Release build failed." }
} finally {
    foreach ($varName in $before.Keys) {
        [Environment]::SetEnvironmentVariable($varName, $before[$varName], "Process")
    }
    $secret.Dispose()
}
