#!/bin/bash
# starts the test database and a phone, then runs run.py
set -u
mkdir -p $OUT
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm.rules > /dev/null; sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
pip install -q --break-system-packages playwright websocket-client || pip install -q playwright websocket-client
mkdir -p /tmp/fb && cat > /tmp/fb/firebase.json <<'J'
{"database":{"rules":"rules.json"},"emulators":{"auth":{"port":9099,"host":"127.0.0.1"},"database":{"port":9000,"host":"127.0.0.1"},"ui":{"enabled":false},"singleProjectMode":false}}
J
cat > /tmp/fb/rules.json <<'J'
{"rules":{".read":false,".write":false,"almadhi":{".read":"auth != null && auth.token.email == 'boss@example.com'",".write":"auth != null && auth.token.email == 'boss@example.com'"}}}
J
(cd /tmp/fb && npx -y firebase-tools@14 emulators:start --only auth,database --project al-madhi-ledger > /tmp/fb.log 2>&1 &)
IMG="system-images;android-$API;google_apis;x86_64"
SM=$ANDROID_HOME/cmdline-tools/latest/bin
$SM/sdkmanager --list 2>/dev/null | grep -oE "system-images;android-3[6-9][^ ]*google_apis[^ ]*x86_64" | sort -u
yes | $SM/sdkmanager --install "$IMG" emulator platform-tools > /tmp/sdk.log 2>&1 || tail -5 /tmp/sdk.log
export PATH=$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH
export ANDROID_AVD_HOME=$HOME/.android/avd
mkdir -p $ANDROID_AVD_HOME
echo no | $SM/avdmanager create avd -n t -k "$IMG" --device pixel_6 --force > /dev/null
printf 'hw.keyboard=no\nhw.ramSize=4096\ndisk.dataPartition.size=6G\nhw.cpu.ncore=4\n' >> $ANDROID_AVD_HOME/t.avd/config.ini
emulator -avd t -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -accel on > /tmp/emu.log 2>&1 &
adb wait-for-device; for i in $(seq 150); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
adb shell input keyevent 82; adb shell settings put secure show_ime_with_hard_keyboard 1; sleep 15
for i in $(seq 60); do curl -s 127.0.0.1:9099 > /dev/null && curl -s 127.0.0.1:9000 > /dev/null && break; sleep 2; done; tail -5 /tmp/fb.log
timeout 2700 python3 test/run.py .. pack/app-debug.apk 2>&1 | tee $OUT/log.txt; RC=${PIPESTATUS[0]}
cp /tmp/fb.log /tmp/emu.log $OUT/ 2>/dev/null
# the real (release) app, signed with a throwaway key: does it start?
keytool -genkeypair -keystore /tmp/k.jks -storepass android -keypass android -alias a -keyalg RSA -dname CN=t -validity 9 2>/dev/null
BT=$(ls -d $ANDROID_HOME/build-tools/3* | sort -V | tail -1); $BT/zipalign -f 4 pack/app-release-unsigned.apk /tmp/r.apk; $BT/apksigner sign --ks /tmp/k.jks --ks-pass pass:android /tmp/r.apk
adb uninstall com.almadhi.nexus > /dev/null; adb install /tmp/r.apk; adb logcat -c; adb shell am start -W -n com.almadhi.nexus/.MainActivity; sleep 25; adb exec-out screencap -p > $OUT/r1-real.png
adb logcat -d | grep -E "FATAL|nexus" | head -20
exit $RC
