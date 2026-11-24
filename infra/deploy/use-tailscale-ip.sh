#!/usr/bin/env bash
# ~/.ssh/config의 edge-1 HostName을 Tailscale IP로 바꾼다. WSL에서는 MagicDNS 이름이 풀리지 않기 때문이다.
#
#   infra/deploy/use-tailscale-ip.sh [Tailscale 이름(기본 serial-edge-1)]
#
# IP는 Windows의 tailscale.exe(WSL) 또는 tailscale(Linux)에서 얻는다. TAILSCALE_BIN으로 실행 파일을 바꿀 수 있다.
set -euo pipefail
name=${1:-serial-edge-1}
config=${SSH_CONFIG:-$HOME/.ssh/config}
bin=${TAILSCALE_BIN:-}
if [[ -z $bin ]]; then
  if [[ -x "/mnt/c/Program Files/Tailscale/tailscale.exe" ]]; then bin="/mnt/c/Program Files/Tailscale/tailscale.exe"
  else bin=tailscale; fi
fi

# tailscale.exe는 줄 끝에 CR을 붙인다
ip=$("$bin" ip -4 "$name" | tr -d '\r' | head -1)
[[ $ip =~ ^100\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Tailscale IP를 얻지 못했다: '$ip'" >&2; exit 1; }

# Host edge-1 블록 안의 HostName만 바꾼다
tmp=$(mktemp)
awk -v ip="$ip" '
  /^Host[ \t]/ { in_edge = ($2 == "edge-1") }
  in_edge && /^[ \t]+HostName[ \t]/ { sub(/HostName[ \t].*/, "HostName " ip) }
  { print }
' "$config" > "$tmp"
cat "$tmp" > "$config" && rm -f "$tmp"
echo "edge-1 -> $name ($ip)"
