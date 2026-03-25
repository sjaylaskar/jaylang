@echo off
REM Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
setlocal
for %%I in ("%~dp0..") do set "ROOT_DIR=%%~fI"
set "JAR_FILE=%ROOT_DIR%\lib\jaylang-all.jar"
if not exist "%JAR_FILE%" set "JAR_FILE=%ROOT_DIR%\lib\jaylang.jar"
java "-Djaylang.home=%ROOT_DIR%" -jar "%JAR_FILE%" compile %*
