@rem Companion app launcher.
@rem
@rem gradle\wrapper\gradle-wrapper.jar is intentionally NOT committed (no binary
@rem blobs in this repository); CI gets Gradle from gradle/actions/setup-gradle.
@rem Generate the wrapper once with: gradle wrapper --gradle-version 8.11.1
@echo off
setlocal

set "APP_HOME=%~dp0"
set "WRAPPER_JAR=%APP_HOME%gradle\wrapper\gradle-wrapper.jar"

if exist "%WRAPPER_JAR%" (
    java -classpath "%WRAPPER_JAR%" org.gradle.wrapper.GradleWrapperMain %*
    exit /b %ERRORLEVEL%
)

where gradle >nul 2>nul
if %ERRORLEVEL%==0 (
    gradle -p "%APP_HOME%" %*
    exit /b %ERRORLEVEL%
)

echo Gradle is unavailable: gradle\wrapper\gradle-wrapper.jar is missing and no gradle was found on PATH. 1>&2
echo Generate the wrapper once with: gradle wrapper --gradle-version 8.11.1 1>&2
exit /b 1
