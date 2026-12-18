param(
    [Parameter(Mandatory)] [string] $Installer,
    [Parameter(Mandatory)] [string] $Actions
)

$ErrorActionPreference = 'Stop'
$engine = New-Object -ComObject WindowsInstaller.Installer

function Invoke-Msi($Object, [string] $Method, [object[]] $Arguments = @()) {
    $Object.GetType().InvokeMember($Method, 'InvokeMethod', $null, $Object, $Arguments)
}

$database = Invoke-Msi $engine OpenDatabase @($Installer, 1)

function Invoke-Sql([string] $Sql, [object[]] $Arguments = @(), [switch] $Select) {
    $view = Invoke-Msi $database OpenView @($Sql)
    try {
        $record = $null
        if ($Arguments.Count) {
            $record = Invoke-Msi $engine CreateRecord @($Arguments.Count)
            for ($index = 0; $index -lt $Arguments.Count; $index++) {
                $value = $Arguments[$index]
                if ($value -is [System.IO.FileInfo]) {
                    [void](Invoke-Msi $record SetStream @(($index + 1), $value.FullName))
                } else {
                    $property = if ($value -is [int]) { 'IntegerData' } else { 'StringData' }
                    [void]$record.GetType().InvokeMember($property, 'SetProperty', $null, $record, @(($index + 1), $value))
                }
            }
        }
        if ($record) { [void](Invoke-Msi $view Execute @($record)) } else { [void](Invoke-Msi $view Execute) }
        if ($Select) {
            $row = Invoke-Msi $view Fetch
            if (!$row) { throw "Missing Windows Installer row for $Sql" }
            $row.GetType().InvokeMember('StringData', 'GetProperty', $null, $row, @(1))
        }
    } finally {
        [void](Invoke-Msi $view Close)
    }
}

function Add-MsiRow([string] $Table, [string[]] $Columns, [object[]] $Values) {
    $fields = ($Columns | ForEach-Object { '`' + $_ + '`' }) -join ', '
    $parameters = ($Columns | ForEach-Object { '?' }) -join ', '
    Invoke-Sql ('INSERT INTO `{0}` ({1}) VALUES ({2})' -f $Table, $fields, $parameters) $Values
}

# Register one visible Settings entry which requests full MSI UI. The MSI's own entry is hidden.
Add-MsiRow Property @('Property', 'Value') @('ARPSYSTEMCOMPONENT', '1')
$secure = Invoke-Sql 'SELECT `Value` FROM `Property` WHERE `Property` = ?' @('SecureCustomProperties') -Select
Invoke-Sql 'UPDATE `Property` SET `Value` = ? WHERE `Property` = ?' @("$secure;DYONTOP_PURGE_DATA", 'SecureCustomProperties')

$component = 'DyOntopUninstallEntry'
Add-MsiRow Component @('Component', 'ComponentId', 'Directory_', 'Attributes', 'KeyPath') @(
    $component, [Guid]::NewGuid().ToString('B'), 'INSTALLDIR', 260, 'DyOntopArpDisplayName'
)
Add-MsiRow FeatureComponents @('Feature_', 'Component_') @('DefaultFeature', $component)
$key = 'Software\Microsoft\Windows\CurrentVersion\Uninstall\Dy-Ontop Studio [ProductCode]'
$values = [ordered]@{
    DisplayName = '[ProductName]'
    DisplayVersion = '[ProductVersion]'
    Publisher = '[Manufacturer]'
    InstallLocation = '[INSTALLDIR]'
    DisplayIcon = '[INSTALLDIR]Dy-Ontop Studio.exe,0'
    UninstallString = '"[System64Folder]msiexec.exe" /x [ProductCode] /qf'
    NoModify = '#1'
    NoRepair = '#1'
}
foreach ($entry in $values.GetEnumerator()) {
    Add-MsiRow Registry @('Registry', 'Root', 'Key', 'Name', 'Value', 'Component_') @(
        "DyOntopArp$($entry.Key)", 1, $key, $entry.Key, $entry.Value, $component
    )
}

Add-MsiRow Binary @('Name', 'Data') @('DyOntopUninstallActions', (Get-Item -LiteralPath $Actions))
Add-MsiRow CustomAction @('Action', 'Type', 'Source', 'Target') @(
    'DyOntopRemovalOptions', 1, 'DyOntopUninstallActions', 'DyOntopRemovalOptions'
)
# Type 1537 is a commit DLL action with user impersonation. Cancel and rollback never delete local data.
Add-MsiRow CustomAction @('Action', 'Type', 'Source', 'Target') @(
    'DyOntopCleanData', 1537, 'DyOntopUninstallActions', 'DyOntopCleanData'
)
Add-MsiRow InstallExecuteSequence @('Action', 'Condition', 'Sequence') @(
    'DyOntopCleanData', 'Installed AND REMOVE="ALL" AND DYONTOP_PURGE_DATA="1" AND NOT UPGRADINGPRODUCTCODE', 6590
)

$interactive = 'Installed AND REMOVE="ALL" AND NOT UPGRADINGPRODUCTCODE'
Add-MsiRow InstallUISequence @('Action', 'Condition', 'Sequence') @('DyOntopRemovalOptions', $interactive, 1295)
foreach ($dialog in @('MaintenanceWelcomeDlg', 'ResumeDlg')) {
    $original = Invoke-Sql 'SELECT `Condition` FROM `InstallUISequence` WHERE `Action` = ?' @($dialog) -Select
    Invoke-Sql 'UPDATE `InstallUISequence` SET `Condition` = ? WHERE `Action` = ?' @("($original) AND NOT ($interactive)", $dialog)
}
Invoke-Sql 'UPDATE `InstallUISequence` SET `Condition` = ? WHERE `Action` = ?' @("NOT ($interactive)", 'ExitDialog')
foreach ($control in @('Remove', 'RemoveNoShield')) {
    Add-MsiRow ControlEvent @('Dialog_', 'Control_', 'Event', 'Argument', 'Condition', 'Ordering') @(
        'VerifyReadyDlg', $control, 'DoAction', 'DyOntopRemovalOptions', 'OutOfDiskSpace <> 1', 0
    )
}

# Keep normal MSI file removal, but do not recursively sweep the chosen installation directory.
Invoke-Sql 'DELETE FROM `WixRemoveFolderEx`'
[void](Invoke-Msi $database Commit)
