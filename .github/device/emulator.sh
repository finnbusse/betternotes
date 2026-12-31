#!/usr/bin/env bash
# emulator.sh <system image>[@<graphics>]   makes a tablet of 2560x1600 at 240 dpi, starts it without a window and waits until it is up, in German.
set -eu
image=${1%@*}
gpu=swiftshader_indirect
case $1 in *@*) gpu=${1##*@};; esac
bin="$ANDROID_HOME/cmdline-tools/latest/bin"
yes | "$bin/sdkmanager" --licenses > /dev/null || true
# The download breaks off now and then, so it gets three tries.
for _ in 1 2 3; do
  "$bin/sdkmanager" "platform-tools" "emulator" "$image" | tail -2
  [ -e "$ANDROID_HOME/${image//;//}/package.xml" ] && [ -x "$ANDROID_HOME/emulator/emulator" ] && break
  sleep 5
done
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
# When the emulator itself crashes: its memory goes into a file here, and gdb says from it what every thread was doing. Only
# the calls are kept (emulator-gdb.txt), the file with the memory is deleted at once.
sudo sysctl -q -w "kernel.core_pattern=$PWD/emulator-core.%p" || true
cat > emulator-run.sh <<'R'
ulimit -c unlimited
emulator -avd tablet -no-window -no-audio -no-boot-anim -no-snapshot -gpu "$1" -accel on -no-metrics
code=$?
[ $code -gt 128 ] && touch emulator-gdb.busy
echo "the emulator ended with $code at $(date -u +%T)"
[ $code -gt 128 ] || exit 0
core=$(ls -t emulator-core.* 2> /dev/null | head -1)
if [ -z "$core" ]; then
  echo "there is no core file" > emulator-gdb.txt
else
  command -v gdb > /dev/null || { sudo apt-get update -qq; sudo apt-get install -y -qq gdb; } > /dev/null 2>&1
  program=$(ls "$ANDROID_HOME"/emulator/qemu/linux-x86_64/qemu-system-x86_64-headless)
  # The thread that crashed is the first one. "info symbol" and the instructions say whether it was in a library or in code made while running.
  timeout 400 gdb -nx -batch -iex "set debuginfod enabled off" -ex "set pagination off" -ex "set print frame-arguments none" \
    -ex "echo == the thread that crashed\\n" -ex "thread" -ex "bt 40" -ex "info symbol \$pc" -ex "x/8i \$pc" -ex "print \$_siginfo.si_signo" -ex "print \$_siginfo._sifields._sigfault.si_addr" \
    -ex "echo == libraries\\n" -ex "info sharedlibrary" -ex "echo == all threads\\n" -ex "thread apply all bt 25" "$program" "$core" > emulator-gdb.txt 2>&1
  echo "gdb ended with $?, the core file had $(stat -c %s "$core") bytes" >> emulator-gdb.txt
fi
rm -f emulator-core.*
rm -f emulator-gdb.busy
R
nohup bash emulator-run.sh "$gpu" > emulator.log 2>&1 &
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
