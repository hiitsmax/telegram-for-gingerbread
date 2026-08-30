#!/bin/sh
set -eu

SDK_ROOT=${ANDROID_HOME:-"$HOME/Library/Android/sdk"}
AVD_NAME=tggb-api10
AVD_HOME=${ANDROID_AVD_HOME:-"$HOME/.android/avd"}
AVD_DIR="$AVD_HOME/$AVD_NAME.avd"
TOOLS_URL=https://dl.google.com/android/repository/tools_r25.2.3-macosx.zip
TOOLS_SHA256=593544d4ca7ab162705d0032fb0c0c88e75bd0f42412d09a1e8daa3394681dc6
IMAGE_URL=https://dl.google.com/android/repository/sys-img/android/armeabi-v7a-10_r05.zip
IMAGE_SHA256=b3c6188ca95bea7299b8325bd3bbd4f504fc85545befec979728f2ed169878df
IMAGE_DIR="$SDK_ROOT/system-images/android-10/default/armeabi-v7a"

die() { echo "errore: $*" >&2; exit 1; }

download() {
  url=$1 output=$2 sha256=$3
  [ -f "$output" ] || curl -L --fail --retry 3 "$url" -o "$output"
  [ "$(openssl dgst -sha256 "$output" | awk '{print $NF}')" = "$sha256" ] || die "checksum errato: $output"
}

setup() {
  [ "$(uname -s)" = Darwin ] && [ "$(uname -m)" = arm64 ] || die "setup supportato solo su macOS Apple Silicon"
  command -v curl >/dev/null && command -v unzip >/dev/null && command -v openssl >/dev/null || die "servono curl, unzip e openssl"
  mkdir -p "$SDK_ROOT" "$AVD_HOME"
  tmp=$(mktemp -d)
  trap 'rm -rf "$tmp"' EXIT INT TERM

  if [ ! -x "$SDK_ROOT/tools/emulator64-arm" ]; then
    download "$TOOLS_URL" "$tmp/tools.zip" "$TOOLS_SHA256"
    unzip -q "$tmp/tools.zip" -d "$SDK_ROOT"
  fi
  if [ ! -f "$IMAGE_DIR/system.img" ]; then
    download "$IMAGE_URL" "$tmp/system-image.zip" "$IMAGE_SHA256"
    mkdir -p "$(dirname "$IMAGE_DIR")"
    unzip -q "$tmp/system-image.zip" -d "$(dirname "$IMAGE_DIR")"
  fi
  mkdir -p "$AVD_DIR"
  cat > "$AVD_HOME/$AVD_NAME.ini" <<EOF
avd.ini.encoding=UTF-8
path=$AVD_DIR
target=android-10
EOF
  cat > "$AVD_DIR/config.ini" <<EOF
AvdId=$AVD_NAME
PlayStore.enabled=false
abi.type=armeabi-v7a
avd.ini.displayname=TGGB Galaxy Next Turbo
hw.audioInput=no
hw.camera.back=none
hw.camera.front=none
hw.cpu.arch=arm
hw.cpu.ncore=1
hw.gps=yes
hw.gpu.enabled=no
hw.initialOrientation=portrait
hw.keyboard=yes
hw.lcd.density=120
hw.lcd.height=320
hw.lcd.width=240
hw.mainKeys=yes
hw.ramSize=278
hw.sdCard=yes
hw.trackBall=no
image.sysdir.1=system-images/android-10/default/armeabi-v7a/
sdcard.size=256M
showDeviceFrame=no
skin.name=240x320
tag.display=Default
tag.id=default
vm.heapSize=24
EOF
  [ -f "$AVD_DIR/userdata-qemu.img" ] || cp -c "$IMAGE_DIR/userdata.img" "$AVD_DIR/userdata-qemu.img"
  echo "VM pronta: $AVD_NAME"
}

run() {
  [ -x "$SDK_ROOT/tools/emulator64-arm" ] && [ -f "$AVD_DIR/config.ini" ] || die "esegui prima: $0 setup"
  exec /usr/bin/arch -x86_64 "$SDK_ROOT/tools/emulator" -avd "$AVD_NAME" -port 5554 -engine classic -no-snapshot -gpu off -no-boot-anim -prop ro.lockscreen.disable.default=true -prop dalvik.vm.heapsize=24m "$@"
}

install() {
  adb="$SDK_ROOT/platform-tools/adb"
  apk="app/build/outputs/apk/debug/app-debug.apk"
  [ -x "$adb" ] || die "adb non trovato in $SDK_ROOT/platform-tools"
  ANDROID_HOME="$SDK_ROOT" ./gradlew :app:assembleDebug
  "$adb" -s emulator-5554 wait-for-device
  "$adb" -s emulator-5554 install -r "$apk"
}

case ${1:-} in
  setup|run|install) command=$1; shift; "$command" "$@" ;;
  *) echo "uso: $0 {setup|run|install} [opzioni emulator]" >&2; exit 2 ;;
esac
