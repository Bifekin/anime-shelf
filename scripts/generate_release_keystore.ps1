param(
    [string]$OutFile = "release-signing.jks",
    [string]$Alias = "animeshelf"
)

if (Test-Path $OutFile) {
    Write-Host "Keystore already exists at $OutFile. Aborting to avoid overwrite." -ForegroundColor Yellow
    exit 1
}

$keytool = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\keytool.exe" } else { "keytool" }
& $keytool -genkeypair -v -keystore $OutFile -keyalg RSA -keysize 2048 -validity 10000 -alias $Alias

if ($LASTEXITCODE -eq 0) {
    Write-Host "`nGenerated $OutFile successfully." -ForegroundColor Green
    Write-Host "Set these environment variables before running .\gradlew.bat assembleRelease:"
    Write-Host "  `$env:ANIME_SHELF_KEYSTORE = '$((Resolve-Path $OutFile).Path)'"
    Write-Host "  `$env:ANIME_SHELF_KEY_ALIAS = '$Alias'"
    Write-Host "  `$env:ANIME_SHELF_STORE_PASSWORD = '<your-store-password>'"
    Write-Host "  `$env:ANIME_SHELF_KEY_PASSWORD = '<your-key-password>'"
}
