#!/usr/bin/env bash
# emulator.sh <system image>[@<graphics>]   makes a tablet of 2560x1600 at 240 dpi, starts it without a window and waits until it is up, in German.
set -eu
image=${1%@*}
gpu=swiftshader_indirect
case $1 in *@*) gpu=${1##*@};; esac
bin="$ANDROID_HOME/cmdline-tools/latest/bin"
yes | "$bin/sdkmanager" --licenses > /dev/null || true
"$bin/sdkmanager" "platform-tools" "emulator" "$image" | tail -2
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
echo "$ANDROID_HOME/platform-tools" >> "$GITHUB_PATH"

export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
echo no | "$bin/avdmanager" create avd -n tablet -k "$image" --force > /dev/null
cat >> "$ANDROID_AVD_HOME/tablet.avd/config.ini" <<'C'
hw.lcd.width=2560
hw.lcd.height=1600
hw.lcd.density=240
hw.initialOrientation=landscape
hw.ramSize=4096
hw.cpu.ncore=4
hw.keyboard=yes
hw.gpu.enabled=yes
disk.dataPartition.size=4G
vm.heapSize=512
C
GPU=$gpu nohup bash -c 'emulator -avd tablet -no-window -no-audio -no-boot-anim -no-snapshot -gpu "$GPU" -accel on -no-metrics; echo "the emulator ended with $? at $(date -u +%T)"' > emulator.log 2>&1 &
up() { for _ in $(seq 1 150); do [ "$(adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ] && return; sleep 2; done; tail -40 emulator.log; exit 1; }
timeout 300 adb wait-for-device
up
adb root || true
sleep 2
timeout 60 adb wait-for-device
if adb shell id | grep -q 'uid=0'; then
  adb shell "setprop persist.sys.locale de-DE; setprop persist.sys.timezone Europe/Berlin; setprop sys.boot_completed 0; stop; sleep 1; start"
  up
fi
adb logcat -G 16M || true
adb shell "settings put global window_animation_scale 1; settings put system screen_off_timeout 1800000; svc power stayon true; wm size; wm density; getprop ro.build.version.release; getprop persist.sys.locale"
adb shell input keyevent 82
