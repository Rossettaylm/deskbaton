#!/usr/bin/env bash
set -euo pipefail
aapt="$1"
apk="$2"
permission=org.deskbaton.clipboardprobe.SAMPLE
case "${apk##*/}" in
    Probe.apk) allowed="$permission" ;;
    ProbeShizuku.apk) allowed="$(printf '%s\n%s' moe.shizuku.manager.permission.API_V23 "$permission")" ;;
    Samples.apk) allowed="" ;;
    *) echo "未知试验包" >&2; exit 2 ;;
esac
permissions="$("$aapt" dump permissions "$apk")"
echo "$permissions"
actual="$(echo "$permissions" | awk -F"'" '/^uses-permission[^:]*:/ {print $2}' | LC_ALL=C sort)"
if [[ "$actual" != "$allowed" ]]; then
    echo "试验包的权限与预期不符" >&2
    exit 1
fi
manifest="$("$aapt" dump xmltree "$apk" AndroidManifest.xml)"
if [[ "${apk##*/}" == Samples.apk ]]; then
    grep -Eq 'android:permission\(.*\)="org\.deskbaton\.clipboardprobe\.SAMPLE"' <<<"$manifest"
else
    grep -Eq 'android:protectionLevel\(.*\)=\(type 0x11\)0x2$' <<<"$manifest"
fi
