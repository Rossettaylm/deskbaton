#!/usr/bin/env bash
# 用临时索引验证工作区，快照只推到 agent 分支，不改变本地分支或暂存区。
set -euo pipefail

usage() {
	echo "用法：scripts/verify-ci.sh [--windows | --full | --pack [windows|macos|all]] [--force]" >&2
	exit 2
}

force=0
workflow=ci.yml
input=scope
case "${1-}" in
	--windows) scope=windows; shift ;;
	--full) scope=full; shift ;;
	--pack)
		workflow=pack.yml
		input=platform
		shift
		scope=all
		case "${1-}" in windows|macos|all) scope=$1; shift ;; esac
		;;
	""|--force) scope=windows ;;
	*) usage ;;
esac
if [[ ${1-} == --force ]]; then force=1; shift; fi
[[ $# == 0 ]] || usage

cd "$(git rev-parse --show-toplevel)"
branch=$(git symbolic-ref --quiet --short HEAD) || { echo "不能在游离 HEAD 上验证。" >&2; exit 1; }
ref="agent/verify-${branch//\//-}"

tmp_index=$(mktemp)
trap 'rm -f "$tmp_index"' EXIT
cp "$(git rev-parse --git-path index)" "$tmp_index"
GIT_INDEX_FILE=$tmp_index git add -A
tree=$(GIT_INDEX_FILE=$tmp_index git write-tree)
changed=$(git diff --name-only --no-renames HEAD "$tree")
if echo "$changed" | grep -E '(^|/)\.env$|(^|/)credentials\.json$|\.pem$|(^|/)id_rsa$|(^|/)secrets\.toml$' >/dev/null; then
	echo "快照含可能的密钥文件，已中止。" >&2
	exit 1
fi

# 相同代码复用远端快照，避免每次 commit-tree 产生不同 SHA。
previous=$(git ls-remote --refs origin "refs/heads/$ref" | cut -f1)
if [[ -n $previous ]] && git cat-file -e "$previous^{commit}" 2>/dev/null &&
	git diff --quiet "$previous" "$tree" -- . ':(exclude,top,glob)*.md' ':(exclude,top)docs/**'; then
	commit=$previous
else
	commit=$(git rev-parse HEAD)
	if [[ -n $changed ]]; then
		commit=$(git commit-tree "$tree" -p HEAD -m "chore: agent 验证快照（不合入）")
	fi
	git push --force-with-lease="refs/heads/$ref:$previous" origin "$commit:refs/heads/$ref"
fi
echo "验证 $ref @ $commit ($workflow / $scope)"

# 同一个 SHA 可以同时有不同范围的运行。名称和两个工作流的 run-name 对应。
title="CI / $scope"
if [[ $workflow == pack.yml ]]; then title="Pack / $scope"; fi
latest_run() {
	gh run list --workflow "$workflow" --branch "$ref" --commit "$commit" --event workflow_dispatch \
		--json databaseId,displayTitle,status,conclusion --jq '.[] | [.databaseId,.displayTitle,.status,.conclusion] | @tsv' |
		awk -F '\t' -v title="$title" '$2 == title && !found++ {print $1, $3, $4}'
}

artifacts_ready() {
	local names
	names=$(gh api "repos/{owner}/{repo}/actions/runs/$1/artifacts" --jq '.artifacts[] | select(.expired == false and .size_in_bytes > 0) | .name') || return 1
	if [[ $workflow == ci.yml ]]; then
		grep -Fxq DeskBaton-windows-dev <<<"$names"
		return
	fi
	if [[ $scope != macos ]]; then grep -Eq '^DeskBaton-.*-windows-x64-setup\.exe$' <<<"$names" || return 1; fi
	if [[ $scope != windows ]]; then grep -Eq '^DeskBaton-.*-macos-aarch64\.dmg$' <<<"$names" || return 1; fi
}

last=$(latest_run)
read -r old_id state conclusion <<<"$last"
id=
if (( !force )) && [[ -n $old_id ]]; then
	if [[ $state != completed ]]; then
		id=$old_id
	elif [[ $conclusion == success ]] && artifacts_ready "$old_id"; then
		echo "复用成功结果：$(gh run view "$old_id" --json url --jq .url)"
		exit 0
	fi
fi

if [[ -z $id ]]; then
	gh workflow run "$workflow" --ref "$ref" -f "$input=$scope"
	for _ in {1..30}; do
		run=$(latest_run)
		read -r id _ <<<"$run"
		if [[ -n $id && $id != "$old_id" ]]; then break; fi
		sleep 2
	done
	if [[ -z $id || $id == "$old_id" ]]; then
		echo "未找到本次 $title 的运行，请检查远端分支是否已更新。" >&2
		exit 1
	fi
fi

echo "等待 ${title}：$(gh run view "$id" --json url --jq .url)"
if ! gh run watch "$id" --exit-status --compact --interval 15 >/dev/null; then
	gh run view "$id" --log-failed | tail -n 100 >&2
	exit 1
fi
artifacts_ready "$id" || { echo "$title 没有可用产物" >&2; exit 1; }
echo "$title 通过"
