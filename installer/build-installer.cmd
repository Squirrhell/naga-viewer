@echo off
setlocal

for %%I in ("%~dp0..") do set "ROOT=%%~fI"
set "PUBLISH_DIR=%ROOT%\server\publish\win-x64"
set "DIST_DIR=%ROOT%\dist"
set "ISCC="

if defined ISCC_PATH if exist "%ISCC_PATH%" set "ISCC=%ISCC_PATH%"
if not defined ISCC (
    for /f "delims=" %%I in ('where ISCC.exe 2^>nul') do if not defined ISCC set "ISCC=%%I"
)
if not defined ISCC if exist "%ProgramFiles(x86)%\Inno Setup 6\ISCC.exe" set "ISCC=%ProgramFiles(x86)%\Inno Setup 6\ISCC.exe"
if not defined ISCC if exist "%ProgramFiles%\Inno Setup 6\ISCC.exe" set "ISCC=%ProgramFiles%\Inno Setup 6\ISCC.exe"

if not defined ISCC (
    echo Inno Setup 6 was not found. Install it or set ISCC_PATH to ISCC.exe.
    exit /b 1
)

where dotnet >nul 2>nul
if errorlevel 1 (
    echo The .NET 11 SDK is required to publish the server.
    exit /b 1
)

if not exist "%DIST_DIR%" mkdir "%DIST_DIR%"
dotnet publish "%ROOT%\server\Naga-Viewer.Server.csproj" -c Release -r win-x64 --self-contained true -p:PublishSingleFile=false -p:DebugType=None -p:DebugSymbols=false -o "%PUBLISH_DIR%"
if errorlevel 1 exit /b 1
if exist "%PUBLISH_DIR%\*.pdb" del /q "%PUBLISH_DIR%\*.pdb"
if exist "%PUBLISH_DIR%\*.pdb" (
    echo Failed to remove debug symbols from the installer payload.
    exit /b 1
)

"%ISCC%" "%~dp0Naga-Viewer.iss"
if errorlevel 1 exit /b 1

echo Installer created: "%DIST_DIR%\Naga-Viewer-Setup-win-x64.exe"
exit /b 0
