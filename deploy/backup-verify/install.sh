#!/usr/bin/env bash
# 홈서버에 백업 복원 검증을 설치한다. 다시 실행해도 된다.
#   사용: sudo deploy/backup-verify/install.sh
# 스크립트는 root 소유 폴더로 복사한다. 저장소를 고친 뒤에는 다시 실행해야 반영된다.
set -euo pipefail

[ "$(id -u)" = 0 ] || { echo "sudo 로 실행하세요" >&2; exit 1; }
SOURCE="$(cd "$(dirname "$0")" && pwd)"
TEXTFILE_DIR=/var/lib/node_exporter/textfile
MONITORING_COMPOSE=/opt/home-server/monitoring/compose.yaml
ROOTFS_LINE="      - '--path.rootfs=/host'"
TEXTFILE_LINE="      - '--collector.textfile.directory=/host$TEXTFILE_DIR'"

install -o root -g root -m 700 "$SOURCE/verify-chainwatch-backup.sh" /opt/home-server/scripts/verify-chainwatch-backup.sh
install -o root -g root -m 644 "$SOURCE/chainwatch-backup-verify.service" "$SOURCE/chainwatch-backup-verify.timer" /etc/systemd/system/
install -d -o root -g root -m 755 /var/lib/node_exporter "$TEXTFILE_DIR"

if ! grep -qF -- '--collector.textfile.directory' "$MONITORING_COMPOSE"; then
  [ "$(grep -cxF -- "$ROOTFS_LINE" "$MONITORING_COMPOSE")" = 1 ] || { echo "$MONITORING_COMPOSE 형식이 예상과 달라 고치지 않았습니다" >&2; exit 1; }
  cp -p "$MONITORING_COMPOSE" "$MONITORING_COMPOSE.before-textfile"
  sed -i "s#^$ROOTFS_LINE\$#&\n$TEXTFILE_LINE#" "$MONITORING_COMPOSE"
  docker compose -f "$MONITORING_COMPOSE" config --quiet || { cp -p "$MONITORING_COMPOSE.before-textfile" "$MONITORING_COMPOSE"; echo "compose 설정 오류로 되돌렸습니다" >&2; exit 1; }
  docker compose -f "$MONITORING_COMPOSE" up -d --no-deps node-exporter
fi

systemctl daemon-reload
systemctl enable --now chainwatch-backup-verify.timer
echo "설치 완료. 바로 한 번 실행하려면: sudo systemctl start chainwatch-backup-verify"
