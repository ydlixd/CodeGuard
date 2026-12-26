@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

set "JAR=CodeGuard.jar"
if not exist "%JAR%" (
  for %%F in ("backend\target\code-review-backend-*.jar") do set "JAR=%%~fF"
)

if not exist "%JAR%" (
  echo 未找到可执行 JAR。请先按 README 构建前后端：cd frontend ^&^& npm ci ^&^& npm run build，然后 cd ..\backend ^&^& mvn clean package
  exit /b 1
)

if not defined CPCM_LICENSE_MODE set "CPCM_LICENSE_MODE=community"

if defined JAVA_OPTS (
  java %JAVA_OPTS% -jar "%JAR%" %*
) else (
  java -jar "%JAR%" %*
)
set "EXITCODE=%ERRORLEVEL%"
if not "%EXITCODE%"=="0" pause
exit /b %EXITCODE%
