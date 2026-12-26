#!/bin/sh
# Puts this folder's StormLight in for the current user, with a menu entry. No administrator needed.
# (On Debian's and Arch's families, use the .deb or .pkg.tar.zst instead: those bring what StormLight needs.)
set -e
here=$(dirname "$(readlink -f "$0")")
id=stormlight
name=StormLight
if [ -e "$here/test-build" ]; then id=stormlight-test; name="StormLight Test"; fi
case "$XDG_DATA_HOME" in /*) share=$XDG_DATA_HOME ;; *) share=$HOME/.local/share ;; esac
home=$share/$id-app
if [ "$here" != "$home" ]; then
  if [ -x "$home/stormlight" ]; then "$home/stormlight" --quit || true; fi
  mkdir -p "$share"
  rm -rf "$home.new"
  cp -a "$here" "$home.new"
  rm -rf "$home"
  mv "$home.new" "$home"
fi
mkdir -p "$share/applications" "$HOME/.local/bin"
ln -sf "$home/stormlight" "$HOME/.local/bin/$id"
quoted=$(printf '%s' "$home/stormlight" | sed 's/[&|\\]/\\&/g')
sed -e "s|@EXEC@|\"$quoted\"|" -e "s|@NAME@|$name|" -e "s|@ID@|$id|" "$home/menu.desktop" > "$share/applications/$id.desktop"
for size in 16 24 32 48 64 128 256; do
  mkdir -p "$share/icons/hicolor/${size}x$size/apps"
  cp "$home/icons/$size.png" "$share/icons/hicolor/${size}x$size/apps/$id.png"
done
command -v update-desktop-database > /dev/null && update-desktop-database -q "$share/applications" || true
echo "$name is in your applications menu. To remove it: $home/uninstall.sh"
missing=
for lib in libmpv.so libpulse-simple.so.0 libnss3.so libGL.so.1; do
  { PATH="$PATH:/sbin:/usr/sbin" ldconfig -p | grep -q "$lib"; } || missing="$missing $lib"
done
if [ -n "$missing" ]; then echo "Still needed from your system's packages:$missing (libmpv plays the films)"; fi
