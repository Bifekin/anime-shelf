# Generate once under the Windows user profile. Never overwrite an existing identity.
$ErrorActionPreference = "Stop"
$jdk = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java.exe' }
$entropy = [byte[]]::new(36)
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
try {
    $rng.GetBytes($entropy)
    $text = [Convert]::ToBase64String($entropy).Replace('+','-').Replace('/','_')
    $protected = ConvertFrom-SecureString (ConvertTo-SecureString $text -AsPlainText -Force)
    $roundTrip = ConvertTo-SecureString $protected
    if ([System.Net.NetworkCredential]::new("animeshelf", $roundTrip).Password -cne $text) {
        throw 'Windows user protection check failed'
    }
    $starter = [Diagnostics.ProcessStartInfo]::new()
    $starter.FileName = $jdk
    $starter.Arguments = '"' + (Join-Path $PSScriptRoot 'ReleaseKey.java') + '"'
    $starter.UseShellExecute = $false
    $starter.CreateNoWindow = $true
    $starter.RedirectStandardInput = $true
    $starter.RedirectStandardOutput = $true
    $child = [Diagnostics.Process]::Start($starter)
    $child.StandardInput.WriteLine($protected)
    $child.StandardInput.WriteLine($text)
    $child.StandardInput.Close()
    $public = $child.StandardOutput.ReadToEnd()
    $child.WaitForExit()
    if ($child.ExitCode -ne 0 -or $public -notmatch '^Certificate SHA-256 [a-f0-9]{64}\s*$') {
        throw 'Generation stopped. Check the existing identity before retrying.'
    }
    Write-Output $public.Trim()
} finally {
    [Array]::Clear($entropy, 0, $entropy.Length)
    $rng.Dispose()
    $text = $null
    if ($roundTrip) { $roundTrip.Dispose() }
}
Write-Output "Back up $HOME\AnimeShelf-Signing\animeshelf.p12 and keep the password offline separately."
Write-Output 'Only on a private screen, use scripts\release.ps1 -RevealPassword.'
