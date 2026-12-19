#!/usr/bin/env bash
set -euo pipefail

app=${1:-target/release/bundle/macos/DeskBaton.app}
if [[ $app == *.dmg ]]; then
    mount=$(mktemp -d)
    hdiutil attach -readonly -nobrowse -mountpoint "$mount" "$app"
    trap 'hdiutil detach "$mount" && rmdir "$mount"' EXIT
    app="$mount/DeskBaton.app"
fi
label=io.github.rossettaylm.deskbaton.sleep
plist="$app/Contents/Library/LaunchDaemons/$label.plist"
helper=Contents/MacOS/deskbaton-sleep-helper

plutil -lint "$plist"
[[ $(plutil -extract Label raw "$plist") == "$label" ]]
[[ $(plutil -extract BundleProgram raw "$plist") == "$helper" ]]
[[ $(/usr/libexec/PlistBuddy -c "Print :MachServices:$label" "$plist") == true ]]
[[ -x "$app/$helper" && -s "$app/$helper" ]]
codesign --verify --deep --strict "$app"
"$app/Contents/MacOS/deskbaton" send --help >/dev/null
echo "睡眠助手、注册文件及应用签名检查通过"
