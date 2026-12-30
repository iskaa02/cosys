#!/bin/zsh
# Builds the Mac app in Release and installs it:   scripts/install-mac.sh [--no-open]
#   → /Applications/Cosys.app
# Quits a running Cosys, swaps the app, restarts the widget process and opens the new one (unless --no-open).
# Pairing, settings and permissions stay: they belong to the bundle id and the signature, not to where the app is.
set -euo pipefail
cd "${0:A:h}/../mac"

open=1
case ${1:-} in
  "") ;;
  --no-open) open=0 ;;
  *) echo "Usage: scripts/install-mac.sh [--no-open]" >&2; exit 2 ;;
esac

dest=/Applications/Cosys.app
new=/Applications/.Cosys-new.app
old=/Applications/.Cosys-old.app
dd=build/Release
built=$PWD/$dd/Build/Products/Release/Cosys.app
log=$PWD/build/install.log
lsregister=/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister

mkdir -p build
echo "Building…"
xcodegen generate -q
if ! xcodebuild -project Cosys.xcodeproj -scheme Cosys -configuration Release -derivedDataPath $dd build >$log 2>&1; then
  grep -E 'error:' $log | sort -u >&2 || tail -20 $log >&2
  echo "Build failed. Full log: $log" >&2
  exit 1
fi
codesign --verify --deep --strict $built

# Copy first, so a failed copy leaves the installed app alone.
rm -rf $new $old
ditto $built $new

if pgrep -xq Cosys; then
  echo "Quitting Cosys…"
  pkill -x Cosys || true
  for _ in {1..50}; do pgrep -xq Cosys || break; sleep 0.1; done
  if pgrep -xq Cosys; then rm -rf $new; echo "Cosys didn't quit. Quit it, then try again." >&2; exit 1; fi
fi

[[ -d $dest ]] && mv $dest $old
if ! mv $new $dest; then [[ -d $old ]] && mv $old $dest; exit 1; fi
rm -rf $old

# Building registers the copy in the build folder too. Forget every copy but the installed one, or cosys:// links
# and the widget may use an old build.
$lsregister -dump 2>/dev/null | sed -nE 's/^path: +(.*\/Cosys\.app) \(0x[0-9a-f]+\)$/\1/p' | sort -u | while read -r app; do
  [[ $app == $dest ]] && continue
  pluginkit -r "$app/Contents/PlugIns/CosysWidget.appex" 2>/dev/null || true
  $lsregister -u "$app" 2>/dev/null || true
done
$lsregister -f $dest
pluginkit -a $dest/Contents/PlugIns/CosysWidget.appex
# macOS keeps the old widget process running, which keeps the old look.
pkill -x CosysWidget || true

(( open )) && open $dest
echo "Installed $dest ($(defaults read $dest/Contents/Info CFBundleShortVersionString))"
