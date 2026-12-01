## alarm stop E2E (emulator)

- device: google/sdk_gphone64_x86_64/emu64xa:15/AE3A.240806.043/12960925:userdebug/dev-keys
- apk: /home/runner/work/calendar-alarm/calendar-alarm/app/androidApp/build/outputs/apk/debug/androidApp-debug.apk

| scenario | result | code | detail |
|---|---|---|---|
| unlocked | PASS | OK | stop UI at +12s; stopped 635ms after tap (audio/service/notification); stop UI gone |
| race | PASS | OK | early stop stopped in 99ms; no audio/service/notification/overlay for 10s |
| locked | PASS | OK | single stop UI (ringing_activity=yes overlay=0); stopped -400ms after tap; keyguard kept |
| locked_screen_on | PASS | OK | single stop UI (ringing_activity=yes overlay=0); stopped 571ms after tap; keyguard kept |
