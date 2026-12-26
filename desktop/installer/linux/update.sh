#!/bin/sh
# Run from a new version unpacked beside the old one: waits for the old to close, swaps the two, and opens the new.
#   update.sh <the old one's folder> <the process to wait for>
home=$1
waiting=$2
here=$(dirname "$(readlink -f "$0")")
i=0
while kill -0 "$waiting" 2> /dev/null && [ $i -lt 120 ]; do sleep 0.5; i=$((i + 1)); done
"$home/stormlight" --quit 2> /dev/null
sleep 2
rm -rf "$home.old"
if mv "$home" "$home.old"; then
  if mv "$here" "$home"; then rm -rf "$home.old"; else mv "$home.old" "$home"; fi
fi
exec "$home/stormlight"
