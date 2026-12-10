# Однократная настройка «Кэфа» через ADB:
#   pm grant WRITE_SECURE_SETTINGS  -> приложение сможет само включать спецвозможность
#   enabled_accessibility_services  -> включает плавающий кэф сразу
#   deviceidle whitelist            -> снимает ограничения батареи
# Запуск: powershell -ExecutionPolicy Bypass -File tools\enable-overlay.ps1 -Serial 192.168.0.15:44853
param(
    [string]$Serial = "",
    [string]$Package = "ru.kefa.app",
    [string]$Service = "ru.kefa.app/ru.kefa.app.KefaOverlayService"
)

$ErrorActionPreference = "Stop"
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { $adb = "adb" }

$device = @()
if ($Serial) { $device = @("-s", $Serial) }

function Run-Adb([string[]]$args) {
    & $adb @device @args
    if ($LASTEXITCODE -ne 0) { throw "adb $($args -join ' ') завершился с кодом $LASTEXITCODE" }
}

$name = if ($Serial) { $Serial } else { "единственное подключённое" }
Write-Host "Устройство: $name"
Run-Adb @("wait-for-device")
Run-Adb @("shell", "pm", "grant", $Package, "android.permission.WRITE_SECURE_SETTINGS")

$current = (& $adb @device shell settings get secure enabled_accessibility_services).Trim()
$list = @($current -split ':' | Where-Object { $_ -and $_ -ne 'null' })
if ($list -notcontains $Service) { $list += $Service }
$joined = $list -join ':'
Run-Adb @("shell", "settings", "put", "secure", "enabled_accessibility_services", $joined)
Run-Adb @("shell", "settings", "put", "secure", "accessibility_enabled", "1")
Run-Adb @("shell", "dumpsys", "deviceidle", "whitelist", "+$Package")

Write-Host "Готово. Спецвозможность включена, ограничения батареи сняты."
Write-Host "Проверка: $(& $adb @device shell settings get secure enabled_accessibility_services)"
