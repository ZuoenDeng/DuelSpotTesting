@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

rem ===== CL257R 工装上位机（Web 版）启动脚本 =====
rem 浏览器只允许通过 http://localhost 或 https 使用 Web Serial，
rem 所以这里起一个本地静态服务器再打开页面。

where python >nul 2>nul
if errorlevel 1 goto nopython

echo 正在启动本地服务器：http://localhost:8099/
echo 浏览器请使用 Chrome 或 Edge；关闭本窗口即停止服务。
start "" http://localhost:8099/
python -m http.server 8099 --bind 127.0.0.1
goto end

:nopython
echo [错误] 未找到 python。
echo 可以用任意静态服务器托管本目录，例如：
echo     npx http-server -p 8099
echo 或直接用 VSCode 的 Live Server 打开 index.html 所在目录。
pause
goto end

:end
endlocal
