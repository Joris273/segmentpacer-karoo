# Baut SegmentPacer-Planer-1.1.exe (PC-Tool zu SegmentPacer).
#
# --onefile   : eine einzelne exe, nichts zu installieren
# --windowed  : keine Konsole im Hintergrund
# --collect-data customtkinter : Theme-Dateien von CustomTkinter, sonst startet die exe nicht
# --exclude-module numpy : zieht Pillow nur optional nach; spart rund die Haelfte der Groesse
#
# adb wird bewusst NICHT mitgeliefert. Es gehoert zum Android-SDK und wird zur Laufzeit
# gesucht (PATH, ueblicher SDK-Pfad, sonst per Dialog waehlbar).
#
# Hinweis: Diese Datei bewusst ohne Umlaute und Sonderzeichen halten. Windows PowerShell
# 5.1 liest .ps1 als ANSI, wodurch UTF-8-Zeichen den Parser zerlegen.

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

Write-Host "Tests..." -ForegroundColor Cyan
& python -m pytest
if ($LASTEXITCODE -ne 0) { throw "Tests fehlgeschlagen - es wird nichts gebaut." }

Write-Host "Baue exe..." -ForegroundColor Cyan
& python -m PyInstaller `
    --onefile `
    --windowed `
    --collect-data customtkinter `
    --exclude-module numpy `
    --name SegmentPacer-Planer-1.1 `
    --distpath dist `
    --workpath build `
    --specpath build `
    --noconfirm `
    main.py
if ($LASTEXITCODE -ne 0) { throw "PyInstaller fehlgeschlagen" }

$exe = Join-Path $PSScriptRoot "dist\SegmentPacer-Planer-1.1.exe"
Write-Host ""
Write-Host "Fertig: $exe" -ForegroundColor Green
