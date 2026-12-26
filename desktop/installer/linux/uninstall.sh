#!/bin/sh
# Takes out the StormLight that install.sh put in. Settings and sign-ins stay.
here=$(dirname "$(readlink -f "$0")")
id=stormlight
if [ -e "$here/test-build" ]; then id=stormlight-test; fi
case "$XDG_DATA_HOME" in /*) share=$XDG_DATA_HOME ;; *) share=$HOME/.local/share ;; esac
case "$XDG_CONFIG_HOME" in /*) config=$XDG_CONFIG_HOME ;; *) config=$HOME/.config ;; esac
if [ "$here" != "$share/$id-app" ]; then
  echo "This copy wasn't put in by install.sh: just delete its folder." >&2
  exit 1
fi
"$here/stormlight" --quit
rm -f "$share/applications/$id.desktop" "$config/autostart/$id.desktop" "$share/icons/hicolor/"*/apps/"$id.png"
if [ "$(readlink "$HOME/.local/bin/$id")" = "$here/stormlight" ]; then rm -f "$HOME/.local/bin/$id"; fi
cd /
rm -rf "$here"
echo "StormLight is removed. Its settings are still in $config/$id."
