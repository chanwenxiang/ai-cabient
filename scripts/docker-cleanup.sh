#!/usr/bin/env bash
set -euo pipefail

DRY_RUN=0
if [[ "${1:-}" == "--dry-run" ]]; then
  DRY_RUN=1
elif [[ $# -gt 0 ]]; then
  echo "usage: $0 [--dry-run]" >&2
  exit 2
fi

ROLLBACK_TAG="${AICABINET_ROLLBACK_TAG:-rollback-before-35b97476-current}"
DEPLOY_DIR="${AICABINET_DEPLOY_DIR:-/data/apps}"
KEEP_TARBALLS="${AICABINET_KEEP_TARBALLS:-3}"

exec 9>/run/lock/aicabinet-docker-cleanup.lock
flock -n 9 || exit 0

protected="$({
  docker ps -q | xargs -r docker inspect --format '{{.Image}}'
  for svc in trade-service device-service jiangyi-gateway; do
    docker image inspect "ai-cabinet/$svc:$ROLLBACK_TAG" --format '{{.Id}}' 2>/dev/null || true
  done
} | sort -u)"

removed=0
kept=0
while read -r id; do
  [[ -n "$id" ]] || continue
  full_id="$(docker image inspect "$id" --format '{{.Id}}' 2>/dev/null || true)"
  [[ -n "$full_id" ]] || continue
  if grep -Fxq "$full_id" <<< "$protected"; then
    kept=$((kept + 1))
    continue
  fi
  if [[ "$DRY_RUN" == "1" ]]; then
    echo "would remove image $full_id"
  elif docker image rm "$full_id" >/dev/null 2>&1; then
    removed=$((removed + 1))
  else
    kept=$((kept + 1))
  fi
done < <(docker image ls -q | sort -u)

if [[ "$DRY_RUN" == "1" ]]; then
  echo "would prune build cache"
else
  docker builder prune -af >/dev/null
fi

mapfile -t tarballs < <(
  find "$DEPLOY_DIR" -maxdepth 1 -type f -name 'prod-src-*.tar.gz' \
    -printf '%T@ %p\n' | sort -nr | cut -d' ' -f2-
)
for ((i = KEEP_TARBALLS; i < ${#tarballs[@]}; i++)); do
  if [[ "$DRY_RUN" == "1" ]]; then
    echo "would remove tarball ${tarballs[$i]}"
  else
    rm -f -- "${tarballs[$i]}"
  fi
done

echo "cleanup dry_run=$DRY_RUN removed_images=$removed kept_or_busy_images=$kept tarballs=${#tarballs[@]} keep=$KEEP_TARBALLS"
