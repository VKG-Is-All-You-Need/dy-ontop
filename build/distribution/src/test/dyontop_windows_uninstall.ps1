param([Parameter(Mandatory)] [string] $Installer)

$ErrorActionPreference = 'Stop'
$Installer = (Resolve-Path -LiteralPath $Installer).Path
$temp = Join-Path $env:RUNNER_TEMP ('studio-uninstall-' + [Guid]::NewGuid().ToString('N'))
$data = Join-Path $env:LOCALAPPDATA 'Dy-Ontop'
$folder = Join-Path $env:LOCALAPPDATA 'Dy-Ontop Studio'
$launcher = Join-Path $folder 'Dy-Ontop Studio.exe'
$apps = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall'
$engine = Join-Path $env:WINDIR 'System32\msiexec.exe'
if ((Test-Path -LiteralPath $data) -or (Test-Path -LiteralPath $folder)) {
    throw 'The installer test requires a fresh Windows user profile.'
}
[void](New-Item -ItemType Directory -Path $temp)

Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class UninstallDialog {
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern IntPtr FindWindow(string cls, string title);
    [DllImport("user32.dll")] public static extern IntPtr GetDlgItem(IntPtr window, int id);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr window);
    [DllImport("user32.dll")] public static extern IntPtr SendMessage(IntPtr window, uint message, IntPtr w, IntPtr l);
    [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr window, uint message, IntPtr w, IntPtr l);
}
'@

function Start-StudioInstall {
    $log = Join-Path $temp 'install.log'
    $process = Start-Process $engine -Wait -PassThru -ArgumentList "/i `"$Installer`" /qn /norestart /l*v `"$log`""
    if ($process.ExitCode -ne 0) { throw "Studio installation failed ($($process.ExitCode))." }
    if (!(Test-Path -LiteralPath $launcher -PathType Leaf)) { throw 'The installed launcher is missing.' }
    $entry = Get-ItemProperty "$apps\Dy-Ontop Studio *"
    if (@($entry).Count -ne 1 -or $entry.DisplayName -ne 'Dy-Ontop Studio') { throw 'The installed apps entry is missing.' }
    return $entry
}

function Invoke-InteractiveUninstall($Entry, [bool] $Clean, [string] $Case) {
    if ($Entry.UninstallString -notmatch '^"([^"]+msiexec\.exe)" (/x \{[0-9a-fA-F-]{36}\} /qf)$') {
        throw 'The installed apps entry does not launch the full Windows uninstaller.'
    }
    $program, $arguments = $Matches[1], $Matches[2]
    $log = Join-Path $temp "$Case.log"
    $process = Start-Process $program -PassThru -ArgumentList "$arguments /norestart /l*v `"$log`""
    $deadline = [DateTime]::UtcNow.AddSeconds(40)
    $window = [IntPtr]::Zero
    while ($window -eq [IntPtr]::Zero -and !$process.HasExited -and [DateTime]::UtcNow -lt $deadline) {
        $window = [UninstallDialog]::FindWindow('#32770', 'Uninstall Dynamic Ontop Studio')
        if ($window -eq [IntPtr]::Zero) { $window = [UninstallDialog]::FindWindow('#32770', '卸载 Dynamic Ontop Studio') }
        if ($window -eq [IntPtr]::Zero) { Start-Sleep -Milliseconds 200 }
    }
    if ($window -eq [IntPtr]::Zero) { throw "The uninstall options did not open for $Case." }
    $checkbox = [UninstallDialog]::GetDlgItem($window, 1001)
    if ($checkbox -eq [IntPtr]::Zero -or [UninstallDialog]::SendMessage($checkbox, 0xF0, 0, 0) -ne [IntPtr]::Zero) {
        throw 'The cleanup checkbox must be visible and unchecked by default.'
    }
    [void][UninstallDialog]::SetForegroundWindow($window)
    if ($Clean) {
        [void][UninstallDialog]::SendMessage($checkbox, 0xF5, 0, 0)
        if ([UninstallDialog]::SendMessage($checkbox, 0xF0, 0, 0) -ne [IntPtr]1) {
            throw 'Clicking the cleanup checkbox did not select it.'
        }
    }
    $remove = [UninstallDialog]::GetDlgItem($window, 1)
    if ($remove -eq [IntPtr]::Zero) { throw 'The Uninstall button is missing.' }
    [void][UninstallDialog]::PostMessage($window, 0x0111, [IntPtr]1, $remove)
    if (!$process.WaitForExit(45000)) { throw "The uninstaller did not finish for $Case." }
    if ($process.ExitCode -ne 0) { throw "Studio removal failed ($($process.ExitCode)) for $Case." }
    if ((Test-Path -LiteralPath $launcher) -or (Test-Path -LiteralPath $Entry.PSPath)) {
        throw "The installed program or Installed Apps entry is still present for $Case."
    }
}

$entry = Start-StudioInstall
$programs = [Environment]::GetFolderPath('Programs')
$startShortcut = Get-ChildItem -LiteralPath $programs -Recurse -Filter 'Dy-Ontop Studio.lnk'
$desktopShortcut = Join-Path ([Environment]::GetFolderPath('DesktopDirectory')) 'Dy-Ontop Studio.lnk'
if (!$startShortcut -or !(Test-Path -LiteralPath $desktopShortcut)) { throw 'Windows shortcuts are missing.' }
python build/distribution/src/test/dyontop_desktop_smoke.py $launcher
if ($LASTEXITCODE -ne 0) { throw 'The installed launcher did not pass the desktop smoke test.' }

# The default location is intentionally used so this exercises the packaged cleanup action.
$drivers = Join-Path $data 'drivers'
$source = Join-Path $temp 'workspace'
[void](New-Item -ItemType Directory -Path $drivers, $source)
Set-Content (Join-Path $source 'business.json') '{"schemaVersion":1}'
Set-Content (Join-Path $source 'orders.properties') 'jdbc.url=jdbc:duckdb:test.duckdb'
Set-Content (Join-Path $source 'orders.obda') '[MappingDeclaration] @collection [['
$saved = Join-Path $data 'business-workspace.zip'
Compress-Archive -Path "$source\*" -DestinationPath $saved
$catalogueSource = Join-Path $temp 'catalogue'
[void](New-Item -ItemType Directory -Path $catalogueSource)
Set-Content (Join-Path $catalogueSource 'studio-workspaces.json') '{"schemaVersion":1,"workspaceIds":[],"layout":{}}'
$catalogue = Join-Path $data 'desktop-workspaces.zip'
Compress-Archive -Path "$catalogueSource\*" -DestinationPath $catalogue
$preferences = Join-Path $data 'desktop-preferences.properties'
Set-Content -LiteralPath $preferences -Value @('# Studio fixture', 'studio.preferences.version=1', 'language=SYSTEM')
$jar = Join-Path $drivers 'h2-2.3.232.jar'
Invoke-WebRequest -UseBasicParsing 'https://repo.maven.apache.org/maven2/com/h2database/h2/2.3.232/h2-2.3.232.jar' -OutFile $jar
if ((Get-FileHash -LiteralPath $jar).Hash -ne '8dae62d22db8982c3dcb3826edb9c727c5d302063a67eef7d63d82de401f07d3') {
    throw 'The test JDBC cache does not match the managed H2 driver.'
}
$outside = Join-Path $temp 'linked-driver-cache'
[void](New-Item -ItemType Directory -Path $outside)
$outsideDriver = Join-Path $outside 'h2-2.3.232.jar'
Copy-Item -LiteralPath $jar -Destination $outsideDriver
$outsideHash = (Get-FileHash -LiteralPath $outsideDriver).Hash
$export = Join-Path $data 'my-export.zip'
Copy-Item -LiteralPath $saved -Destination $export
$database = Join-Path $data 'my-business.duckdb'
Set-Content -LiteralPath $database -Value 'User database fixture'
$otherDriver = Join-Path $drivers 'mysql-connector-j-8.4.0.jar'
Set-Content -LiteralPath $otherDriver -Value 'User file with a managed driver filename'
$installExport = Join-Path $folder 'my-install-dir-export.zip'
Copy-Item -LiteralPath $export -Destination $installExport
$owned = @($saved, $catalogue, $preferences, $jar)
$protected = @($export, $database, $otherDriver, $installExport) | Get-FileHash

Invoke-InteractiveUninstall $entry $false 'keep-data'
foreach ($path in $owned) {
    if (!(Test-Path -LiteralPath $path)) { throw 'Uninstall with the unchecked option deleted local data.' }
}
if ((Test-Path -LiteralPath $startShortcut.FullName) -or (Test-Path -LiteralPath $desktopShortcut)) {
    throw 'Windows shortcuts are still present after removal.'
}
if ((Get-FileHash -LiteralPath $installExport).Hash -ne ($protected | Where-Object Path -eq $installExport).Hash) {
    throw 'Normal uninstall changed a user export in the installation folder.'
}
Remove-Item -LiteralPath $installExport

$entry = Start-StudioInstall
Copy-Item -LiteralPath $export -Destination $installExport
Invoke-InteractiveUninstall $entry $true 'clean-data'
foreach ($path in $owned) {
    if (Test-Path -LiteralPath $path) { throw "A managed Studio file remained after cleanup: $path" }
}
foreach ($item in $protected) {
    if ((Get-FileHash -LiteralPath $item.Path).Hash -ne $item.Hash) { throw "A user file changed: $($item.Path)" }
}

Remove-Item -LiteralPath $installExport
Move-Item -LiteralPath $drivers -Destination (Join-Path $data 'unmanaged-driver-files')
[void](New-Item -ItemType Junction -Path $drivers -Target $outside)
$entry = Start-StudioInstall
$productCode = [regex]::Match($entry.UninstallString, '\{[0-9a-fA-F-]{36}\}').Value
$quiet = Start-Process $engine -Wait -PassThru -ArgumentList "/x $productCode /qn /norestart DYONTOP_PURGE_DATA=1"
if ($quiet.ExitCode -ne 0 -or (Get-FileHash -LiteralPath $outsideDriver).Hash -ne $outsideHash) {
    throw 'The uninstaller did not safely leave the external cache target alone.'
}
Write-Output 'Actual Installed Apps uninstaller verified. Unchecked removal kept local data. Checked removal deleted only the managed workspace, settings and JDBC cache. Cleanup did not follow a junction.'
