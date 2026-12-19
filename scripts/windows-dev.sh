#!/usr/bin/env bash
set -euo pipefail

usage() {
	echo '用法：scripts/windows-dev.sh status | verify [--native] | build [--native] | deploy [--native|Windows 二进制目录] | restart | test | logs | show [handoff|devices|local] | screenshot [handoff|devices|local] | hide | rollback | stop | roundtrip --hardware' >&2
	exit 2
}

cd "$(git rev-parse --show-toplevel)"
host=${DESKBATON_SSH_HOST:-deskbaton-win}
[[ $host =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ ]] || usage
options=(-o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=8)
action=${1:-}
tab=handoff
case "$action" in
	status|restart|test|logs|hide|rollback|stop) [[ $# == 1 ]] || usage ;;
	roundtrip) [[ $# == 2 && $2 == --hardware ]] || usage ;;
	show|screenshot)
		[[ $# -le 2 ]] || usage
		tab=${2:-handoff}
		case "$tab" in handoff|devices|local) ;; *) usage ;; esac
		;;
	watch|build|deploy|verify)
		[[ $# -le 2 ]] || usage
		if [[ $action == watch && $# != 1 ]]; then usage; fi
		if [[ $action == verify && $# == 2 && $2 != --native ]]; then usage; fi
		if [[ $# == 1 ]]; then
			export PATH="$PATH:${CARGO_HOME:-$HOME/.cargo}/bin"
			if command -v brew >/dev/null; then
				export PATH="$(brew --prefix llvm)/bin:$PATH"
			fi
			export CARGO_TARGET_DIR="$PWD/target/xwin"
			CARGO_PROFILE_DEV_DEBUG=0 cargo xwin build --locked --target x86_64-pc-windows-msvc -p baton-gui -p baton-cli -p baton-agent
			[[ $action == build ]] && exit 0
			set -- "$action" "$CARGO_TARGET_DIR/x86_64-pc-windows-msvc/debug"
		fi
		if [[ $2 != --native ]]; then
			[[ $action == deploy || $action == verify || $action == watch ]] || usage
			for name in deskbaton-cli.exe deskbaton-gui.exe deskbaton.exe; do
				[[ -f "$2/$name" && ! -L "$2/$name" ]] || { echo "缺少普通文件 $2/$name" >&2; exit 2; }
			done
			if [[ $action == verify ]]; then action=verify-bin; elif [[ $action == deploy ]]; then action=install; fi
		fi
		;;
	*) usage ;;
esac

remote() {
	ssh "${options[@]}" "$host" "$@"
}

bundle=none
case "$action" in
	watch|build|deploy|install|verify|verify-bin)
		bundle=$(mktemp)
		trap 'rm -f "$bundle"' EXIT
		export COPYFILE_DISABLE=1
		if [[ $action == install || $action == verify-bin || $action == watch ]]; then
			tar -cf "$bundle" -C "$2" deskbaton-gui.exe deskbaton-cli.exe deskbaton.exe
		else
			git ls-files --cached --others --exclude-standard -z -- Cargo.toml Cargo.lock .github/workflows/ci.yml .github/workflows/pack.yml crates |
				while IFS= read -r -d '' path; do
					[[ -f "$path" && ! -L "$path" ]] || continue
					case "$path" in
						Cargo.*|.github/workflows/ci.yml|.github/workflows/pack.yml|crates/*/Cargo.toml|crates/*/build.rs|crates/*/src/*.rs|crates/*/tests/*.rs|crates/*/native/*.[chm]|crates/baton-gui/Info.plist|crates/baton-gui/tauri.conf.json|crates/baton-gui/capabilities/*.json|crates/baton-gui/icons/*.png|crates/baton-gui/icons/*.ico|crates/baton-gui/ui/*.html|crates/baton-gui/ui/*.js|crates/baton-gui/ui/*.css|crates/baton-gui/ui/fonts/*.woff2|crates/baton-gui/ui/fonts/*.txt|crates/baton-gui/windows/*.nsh)
							printf '%s\0' "$path" ;;
					esac
				done | tar -cf "$bundle" --null -T -
		fi
		;;
esac

remote 'powershell.exe -NoProfile -NonInteractive -Command "New-Item -ItemType Directory -Force -Path $env:USERPROFILE\DeskBatonDev -ErrorAction Stop | Out-Null"'
digest=none
if [[ $bundle != none ]]; then
	digest=$(shasum -a 256 "$bundle" | cut -d' ' -f1)
	scp -q "${options[@]}" "$bundle" "$host:DeskBatonDev/$digest.tar"
fi
scp -q "${options[@]}" scripts/windows-dev.ps1 "$host:DeskBatonDev/windows-dev.ps1"
run_helper() {
	remote "powershell.exe -NoLogo -NoProfile -NonInteractive -File DeskBatonDev\\windows-dev.ps1 -Action $1 -Tab $tab -Digest $digest"
}

if [[ $action == roundtrip ]]; then
	command -v jq >/dev/null || { echo "往返验证需要 jq" >&2; exit 1; }
	cargo build --locked -p baton-cli
	cli=${CARGO_TARGET_DIR:-target}/debug/deskbaton-cli
	local_state=$("$cli" debug status)
	peer=$(jq -er 'select(.lab == false and .state.state == "holding") | [.peers[] | select(.online)] | select(length == 1) | .[0].name' <<<"$local_state")
	me=$(jq -er '.name' <<<"$local_state")
	run_helper live | jq -e --arg peer "$peer" --arg me "$me" '
		.lab == false and .name == $peer and .state.state == "idle" and
		([.peers[] | select(.online)] | length == 1 and .[0].name == $me and .[0].holding)' >/dev/null
	run_helper arm | jq -e '.armed_seconds > 0' >/dev/null
	"$cli" debug handoff -- "$peer"
	deadline=$((SECONDS+40))
	taken=0
	while (( SECONDS < deadline )); do
		local_state=$("$cli" debug status)
		if jq -e --arg peer "$peer" '.state.state == "idle" and any(.peers[]; .name == $peer and .online and .holding)' <<<"$local_state" >/dev/null; then
			taken=1
		elif [[ $taken == 1 ]] && jq -e '.state.state == "holding"' <<<"$local_state" >/dev/null; then
			run_helper live | jq -e --arg me "$me" '.state.state == "idle" and any(.peers[]; .name == $me and .online and .holding)' >/dev/null
			echo "双端已确认真实交棒往返"
			exit 0
		fi
		sleep 0.3
	done
	echo "未能确认自动交回，请核对输入源，必要时从显示器菜单切回" >&2
	exit 1
fi
run_helper "$action"
if [[ $action == screenshot ]]; then
	mkdir -p target/windows-dev
	scp -q "${options[@]}" "$host:DeskBatonDev/$tab.png" "target/windows-dev/$tab.png"
	printf '面板截图 %s/target/windows-dev/%s.png\n' "$PWD" "$tab"
fi
