# 운영 서버를 처음 띄울 때 한 번 실행된다(cloud-init, root). 로그: /var/log/cloud-init-output.log
# 비밀값을 넣지 않는다. 이 내용은 Lightsail 에 그대로 남는다.
#
# Lightsail 은 이 내용 앞에 자기 초기화 스크립트를 붙여 sh(dash)로 실행한다. 그래서 이 파일은 sh 문법만 쓰고,
# 실제 설치는 bash 스크립트(/usr/local/sbin/checkout-bootstrap.sh)로 써서 실행한다.
# 그 파일은 서버에 남으므로, 설치가 중간에 실패하면 고친 뒤 sudo 로 다시 실행할 수 있다(여러 번 실행해도 된다).
mkdir -p /usr/local/sbin
cat >/usr/local/sbin/checkout-bootstrap.sh <<'BOOTSTRAP'
#!/bin/bash
set -euxo pipefail
export DEBIAN_FRONTEND=noninteractive

apt-get update
apt-get install -y ca-certificates curl gnupg unattended-upgrades

# 보안 업데이트 자동 적용. 커널 업데이트 뒤 재부팅은 자동으로 하지 않는다(사람이 시점을 고른다).
cat >/etc/apt/apt.conf.d/20auto-upgrades <<'CONF'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
CONF

# swap 2GB. 메모리가 모자랄 때 앱이 강제 종료되지 않게 받친다.
# 단계마다 확인해 중간에 멈춘 뒤 다시 실행해도 끝까지 맞춘다.
[ -f /swapfile ] || fallocate -l 2G /swapfile
chmod 600 /swapfile
blkid -t TYPE=swap /swapfile >/dev/null 2>&1 || mkswap /swapfile
swapon --show=NAME --noheadings | grep -qx /swapfile || swapon /swapfile
grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' >>/etc/fstab
echo 'vm.swappiness=10' >/etc/sysctl.d/90-swappiness.conf
sysctl --system

# journald 가 디스크를 1GB 넘게 쓰지 않게 한다. 컨테이너 로그도 journald 로 모인다.
mkdir -p /etc/systemd/journald.conf.d
cat >/etc/systemd/journald.conf.d/size.conf <<'CONF'
[Journal]
SystemMaxUse=1G
CONF
systemctl restart systemd-journald

# Docker CE (공식 저장소)
install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
chmod a+r /etc/apt/keyrings/docker.asc
# shellcheck source=/dev/null
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" >/etc/apt/sources.list.d/docker.list
apt-get update
apt-get install -y docker-ce docker-ce-cli containerd.io docker-compose-plugin

# 컨테이너 로그는 journald 로, Docker 데몬을 재시작(업데이트)해도 컨테이너는 계속 돈다.
cat >/etc/docker/daemon.json <<'CONF'
{
  "log-driver": "journald",
  "live-restore": true,
  "no-new-privileges": true
}
CONF
systemctl enable docker
systemctl restart docker

# 앱 폴더. compose.yaml, Caddyfile, .env 를 둔다.
mkdir -p /srv/checkout
chmod 750 /srv/checkout

# 일주일 넘게 쓰지 않은 이미지를 매주 지운다(디스크 확보).
cat >/etc/systemd/system/docker-image-prune.service <<'UNIT'
[Unit]
Description=Remove unused Docker images older than 7 days

[Service]
Type=oneshot
ExecStart=/usr/bin/docker image prune --all --force --filter until=168h
UNIT
cat >/etc/systemd/system/docker-image-prune.timer <<'UNIT'
[Unit]
Description=Weekly Docker image prune

[Timer]
OnCalendar=weekly
Persistent=true

[Install]
WantedBy=timers.target
UNIT
systemctl daemon-reload
systemctl enable --now docker-image-prune.timer

# SSM 에이전트. 등록(활성화 코드)은 사람이 브라우저 SSH 로 한다.
snap list amazon-ssm-agent >/dev/null 2>&1 || snap install amazon-ssm-agent --classic

# AWS CLI. .env 만들기(SSM 파라미터 읽기)와 DB 백업 올리기에 쓴다. 자격 증명은 SSM 노드 역할이다.
snap list aws-cli >/dev/null 2>&1 || snap install aws-cli --classic
BOOTSTRAP
chmod 700 /usr/local/sbin/checkout-bootstrap.sh
/usr/local/sbin/checkout-bootstrap.sh
