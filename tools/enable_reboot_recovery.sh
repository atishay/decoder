#!/system/bin/sh
for i in 0 1 2 3 5 6 7 8 9 10 11 12 13 14 15
do
  sed -i "s/name=\"reboot_if_stalled_$i\" value=\"false\"/name=\"reboot_if_stalled_$i\" value=\"true\"/" shared_prefs/settings.xml
done
