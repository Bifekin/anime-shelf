param(
    [switch]$RevealPassword,
    [switch]$Offline,
    [switch]$Emulator,
    [switch]$Archive,
    [switch]$WithMigration,
    [string]$SigningDirectory = (Join-Path $HOME "AnimeShelf-Signing")
)
$ErrorActionPreference = "Stop"
$secret = ConvertTo-SecureString ([IO.File]::ReadAllText((Join-Path $SigningDirectory "password.dpapi")))
$credential = [System.Net.NetworkCredential]::new("animeshelf", $secret)
if ($RevealPassword) {
    Add-Type -AssemblyName System.Windows.Forms
    [void][System.Windows.Forms.MessageBox]::Show($credential.Password, "Save offline separately from animeshelf.p12")
    return
}
$project = Split-Path -Parent $PSScriptRoot
$settings = @{
    ANIME_SHELF_KEYSTORE = (Resolve-Path -LiteralPath (Join-Path $SigningDirectory "animeshelf.p12")).Path
    ANIME_SHELF_STORE_PASSWORD = $credential.Password
    ANIME_SHELF_KEY_PASSWORD = $credential.Password
    ANIME_SHELF_KEY_ALIAS = "animeshelf"
}
$before = @{}
try {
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
