@echo off
setlocal
call "E:\devtools\VSBuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul
if errorlevel 1 exit /b 1

set JDK_HOME=D:\develop\jdk\microsoft-jdk-21.0.10-windows-x64\jdk-21.0.10+7
set GHOSTTY_DIR=e:\develop\workspace\jetpackcomposeterminal\native\libghostty-vt\ghostty-vt-1.0.2-x86_64-windows-gnu
set OUT_DIR=e:\develop\workspace\jetpackcomposeterminal\src\main\resources\win32-x86-64
set SRC_DIR=e:\develop\workspace\jetpackcomposeterminal\native\jni

if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"

cl /nologo /O2 /LD /MD /W3 ^
  /I"%JDK_HOME%\include" ^
  /I"%JDK_HOME%\include\win32" ^
  /I"%GHOSTTY_DIR%\include" ^
  "%SRC_DIR%\conpty_jni.c" ^
  "%SRC_DIR%\ghostty_jni.c" ^
  "%GHOSTTY_DIR%\lib\ghostty-vt.lib" ^
  kernel32.lib ^
  /Fe:"%OUT_DIR%\winterm_native.dll" ^
  /Fo:"%SRC_DIR%\\"

if errorlevel 1 exit /b 1
del /q "%SRC_DIR%\*.obj" "%OUT_DIR%\winterm_native.exp" "%OUT_DIR%\winterm_native.lib" 2>nul
echo Built "%OUT_DIR%\winterm_native.dll" successfully!
