param(
    [string]$SdkPath = "",
    [string]$ModelRepository = "",
    [string]$Gradle = "",
    [string]$TestTempDirectory = "",
    [switch]$Offline,
    [switch]$Verify
)

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot
if (-not $env:JAVA_HOME) { throw "Set JAVA_HOME to JDK 17 first." }
if (-not $SdkPath) { $SdkPath = $env:ANDROID_HOME }
if (-not $SdkPath) { $SdkPath = $env:ANDROID_SDK_ROOT }
if (-not $SdkPath) { throw "Set ANDROID_HOME or provide -SdkPath." }
$env:ANDROID_HOME = (Resolve-Path -LiteralPath $SdkPath).Path
if (-not (Test-Path -LiteralPath (Join-Path $env:ANDROID_HOME "platforms/android-36/android.jar"))) {
    throw "Android SDK Platform 36 is required."
}
if (-not $ModelRepository) {
    $bundledRepository = Join-Path $projectRoot "../../build-dependencies/maven"
    if (Test-Path -LiteralPath $bundledRepository) { $ModelRepository = $bundledRepository }
}
if (-not $Gradle) { $Gradle = Join-Path $projectRoot "gradlew.bat" }
$gradleArguments = @("-p", $projectRoot, "--no-daemon", "--console=plain")
if ($ModelRepository) {
    $repositoryPath = (Resolve-Path -LiteralPath $ModelRepository).Path
    $gradleArguments += "-PautoTagDependencyCache=$repositoryPath"
}
if ($Offline) { $gradleArguments += "--offline" }
if ($TestTempDirectory) {
    New-Item -ItemType Directory -Force -Path $TestTempDirectory | Out-Null
    $testDirectory = (Resolve-Path -LiteralPath $TestTempDirectory).Path
    $env:JAVA_TOOL_OPTIONS = ($env:JAVA_TOOL_OPTIONS + ' "-Djava.io.tmpdir=' + $testDirectory + '"').Trim()
}
if ($Verify) {
    $gradleArguments += ":app:testDebugUnitTest"
    foreach ($test in @("HomeBackTest", "AssistFlowTest", "AssistReviewTest", "AssistSessionTest", "AssistNavigationTest", "AutoTagFlowTest", "ModelRecommendationsTest", "ModelTasksTest", "AccelerationTest", "TagDraftTest", "TagEditorUiTest", "TagSectionUiTest", "TagChipStyleTest", "ActionBarsTest", "ViewerTabletTest", "Feedback48Test.viewerActionsPopupRatingAndFullPathAreConsistent", "Feedback52Test.selectionRatingSubmenuUsesTheOriginalSelection", "ActivitySmokeTest.backCancelsSelectionAndReloadDoesNotLeaveAnEmptyActionBar",
            "SettingsLayoutTest", "SettingsRowsTest", "SettingsTransferTest", "SettingsDiagnosticsTest")) {
        $gradleArguments += @("--tests", "*$test")
    }
}
$gradleArguments += @(":app:assemblePreview", ":app:lintPreview")
& $Gradle @gradleArguments
if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE." }
Write-Output (Join-Path $projectRoot "app/build/outputs/apk/preview")
