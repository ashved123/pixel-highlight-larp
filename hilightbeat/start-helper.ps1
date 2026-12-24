# Starts the LED helper as the adb shell user. Run again after every phone reboot.
# Connect first: Developer options > Wireless debugging, then adb pair / adb connect.
$apk = (adb shell pm path com.hilightbeat) -replace '^package:', ''
if (-not $apk) { Write-Error 'App not installed, or no device connected.'; exit 1 }

# stop an older helper so the port is free
adb shell "pkill -f com.hilightbeat.HiLightHelper"
adb shell "CLASSPATH=$apk setsid nohup app_process /system/bin com.hilightbeat.HiLightHelper >/data/local/tmp/hilightbeat.log 2>&1 &"
Start-Sleep -Seconds 2
adb shell cat /data/local/tmp/hilightbeat.log
