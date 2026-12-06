#!/bin/bash
# Сборка Lucia на Маке: JDK, Android SDK, лицензии, сборка.
# Запускается как `bash /tmp/android_setup.sh` и пишет всё в /tmp/android_setup.log
set -u
LOG=/tmp/android_setup.log
exec > >(tee -a "$LOG") 2>&1
echo "=== $(date) старт ==="
export PATH="/opt/homebrew/bin:$PATH"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"

PROJECT="$HOME/minis-plus/src/android"
if [ ! -d "$PROJECT" ]; then
  echo "НЕТ ПРОЕКТА: $PROJECT"
  echo "Клонировать: git clone https://github.com/luciaspecula/lucia.git ~/minis-plus"
  exit 1
fi

echo "--- 1. Java ---"
if /usr/libexec/java_home -v 17 >/dev/null 2>&1; then
  export JAVA_HOME=$(/usr/libexec/java_home -v 17)
  echo "JDK 17 найден: $JAVA_HOME"
else
  echo "JDK 17 нет, ставлю через brew (может занять несколько минут)"
  brew install openjdk@17 2>&1 | tail -3
  export JAVA_HOME="/opt/homebrew/opt/openjdk@17"
fi
"$JAVA_HOME/bin/java" -version 2>&1 | head -2

echo "--- 2. Android SDK ---"
if [ ! -d "$ANDROID_HOME/cmdline-tools/latest/bin" ]; then
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  cd /tmp
  echo "качаю commandline-tools"
  curl -sSL -o cmdtools.zip https://dl.google.com/android/repository/commandlinetools-mac-11076708_latest.zip || { echo "СБОЙ СКАЧИВАНИЯ"; exit 1; }
  unzip -q -o cmdtools.zip -d "$ANDROID_HOME/cmdline-tools"
  mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest" 2>/dev/null || true
fi
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
which sdkmanager || { echo "СБОЙ: sdkmanager не найден"; exit 1; }

echo "--- 3. Лицензии и пакеты ---"
yes | sdkmanager --licenses >/dev/null 2>&1
sdkmanager "platform-tools" "platforms;android-36" "build-tools;36.0.0" 2>&1 | tail -5

echo "--- 4. local.properties ---"
echo "sdk.dir=$ANDROID_HOME" > "$PROJECT/local.properties"
echo "JAVA_HOME=$JAVA_HOME" >> "$PROJECT/gradle.properties"

echo "--- 5. Сборка ---"
cd "$PROJECT"
chmod +x gradlew
export JAVA_HOME
./gradlew --no-daemon assembleGithubDebug 2>&1 | tail -60

echo "=== $(date) финиш ==="
ls -lh "$PROJECT/app/build/outputs/apk/github/debug/" 2>/dev/null | tail -3