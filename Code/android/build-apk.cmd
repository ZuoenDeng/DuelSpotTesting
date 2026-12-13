@echo off
chcp 65001 >nul
setlocal

rem ============================================================
rem  双点毛细管压接工装 - 构建 APK（Windows）
rem  依赖（均在仓库 .tmp 下，不入库）：
rem    .tmp\toolchain\jdk\jdk-17.0.21.1+2       JDK 17
rem    .tmp\android\sdk                         Android SDK（platform 34 / build-tools 34 / ndk 26.1）
rem    .tmp\android\gradle-8.10.2               Gradle 8.10.2
rem  首次使用前若 NDK 头文件被 DLP 加密：
rem    "C:\Users\zedeng\Desktop\文档解密工具\DocDecrypt.exe" --cli ^
rem      --src "%SDK%\ndk\26.1.10909125" --inplace 1
rem ============================================================

set "ROOT=%~dp0..\.."
pushd "%~dp0"

set "JAVA_HOME=%ROOT%\.tmp\toolchain\jdk\jdk-17.0.21.1+2"
set "ANDROID_HOME=%ROOT%\.tmp\android\sdk"
set "ANDROID_SDK_ROOT=%ANDROID_HOME%"
set "GRADLE_USER_HOME=%ROOT%\.tmp\android\gradle-home"
set "GRADLE=%ROOT%\.tmp\android\gradle-8.10.2\bin\gradle.bat"

if not exist "%GRADLE%" (
    echo [错误] 未找到 Gradle：%GRADLE%
    popd & exit /b 1
)

call "%GRADLE%" --no-daemon --console=plain :app:assembleDebug
if errorlevel 1 (
    echo.
    echo [失败] 编译未通过，请查看上面的输出。
    popd & exit /b 1
)

set "APK=app\build\outputs\apk\debug\app-debug.apk"
if not exist "%APK%" (
    echo [错误] 未生成 APK：%APK%
    popd & exit /b 1
)

if not exist "%ROOT%\dist" mkdir "%ROOT%\dist"
copy /y "%APK%" "%ROOT%\dist\DuelSpotStepper-debug.apk" >nul
echo.
echo [完成] APK 已输出到：%ROOT%\dist\DuelSpotStepper-debug.apk
popd
endlocal
