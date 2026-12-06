@echo off
setlocal
set "DEMO_VERSION=5.0.1"
set "DEMO_HASH=b12a2c4ee8be317422451fc7dcf8ee20a71b5ea7ef9ad73ddd825a25316227a5"
set "DEMO_ARCHIVE=scrcpy-win64-v%DEMO_VERSION%.zip"
set "DEMO_URL=https://github.com/Genymobile/scrcpy/releases/download/v%DEMO_VERSION%/%DEMO_ARCHIVE%"
set "DEMO_HOME=%LOCALAPPDATA%\AlertaTexcoco\Proyeccion"
set "DEMO_INSTALL=%DEMO_HOME%\scrcpy-win64-v%DEMO_VERSION%"
set "DEMO_TOOL=%DEMO_INSTALL%"
if exist "%~dp0scrcpy-win64-v%DEMO_VERSION%\scrcpy.exe" set "DEMO_TOOL=%~dp0scrcpy-win64-v%DEMO_VERSION%"

if not exist "%DEMO_TOOL%\scrcpy.exe" call :preparar
if not exist "%DEMO_TOOL%\scrcpy.exe" goto error
if /i "%~1"=="/preparar" (
    echo scrcpy %DEMO_VERSION% esta listo para la demostracion.
    exit /b 0
)

echo Conecta un solo telefono por USB, desbloquealo y permite la depuracion.
echo Abre Alerta Texcoco desde el telefono. Cierra esta ventana al terminar.
pushd "%DEMO_TOOL%" || goto error
scrcpy.exe --select-usb --no-control --no-audio --no-clipboard-autosync --video-codec=h264 --hwdec=disabled --render-driver=software --max-size=1024 --max-fps=30 --window-title="Alerta Texcoco - demostracion"
set "DEMO_RESULT=%errorlevel%"
popd
if not "%DEMO_RESULT%"=="0" goto error
exit /b 0

:preparar
set "DEMO_STAGE=%DEMO_HOME%\instalacion-%RANDOM%-%RANDOM%"
mkdir "%DEMO_STAGE%" || exit /b 1
set "DEMO_ZIP=%DEMO_STAGE%\%DEMO_ARCHIVE%"
echo Descargando scrcpy %DEMO_VERSION% del repositorio oficial...
curl.exe --fail --location --silent --show-error --connect-timeout 15 --max-time 120 --output "%DEMO_ZIP%" "%DEMO_URL%"
if errorlevel 1 exit /b 1

powershell.exe -NoProfile -NonInteractive -Command "$ErrorActionPreference='Stop'; $sha = [Security.Cryptography.SHA256]::Create(); try { $hash = [BitConverter]::ToString($sha.ComputeHash([IO.File]::ReadAllBytes($env:DEMO_ZIP))).Replace('-','') } finally { $sha.Dispose() }; if ($hash -ne $env:DEMO_HASH) { throw 'El ZIP no coincide con el publicado por Genymobile.' }; Add-Type -AssemblyName System.IO.Compression.FileSystem; [IO.Compression.ZipFile]::ExtractToDirectory($env:DEMO_ZIP, $env:DEMO_STAGE); $carpeta = Join-Path $env:DEMO_STAGE ('scrcpy-win64-v' + $env:DEMO_VERSION); if (!(Test-Path -LiteralPath (Join-Path $carpeta 'scrcpy.exe'))) { throw 'El ZIP no contiene scrcpy.exe.' }; if (!(Test-Path -LiteralPath $env:DEMO_INSTALL)) { [IO.Directory]::Move($carpeta, $env:DEMO_INSTALL) }"
set "DEMO_RESULT=%errorlevel%"
if "%DEMO_RESULT%"=="0" (
    del /q "%DEMO_ZIP%" 2>nul
    rmdir "%DEMO_STAGE%" 2>nul
)
exit /b %DEMO_RESULT%

:error
echo.
echo No se pudo abrir la proyeccion. Revisa el cable, la autorizacion USB y el mensaje anterior.
if /i not "%~1"=="/preparar" pause
exit /b 1
