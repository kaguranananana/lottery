#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../../../.."
stack=perkflow-interfaces/src/test/resources/mq-e2e
# 使用固定的本机隔离端口，避免连接正在运行的开发库或 Broker。
docker compose -f "$stack/docker-compose.yml" up -d --wait
bash "$stack/create-topics.sh" perkflow-rocketmq-e2e-broker-1 19911
mvn -pl perkflow-interfaces -am \
  '-Dtest=DemoAccountsManualIT' \
  -Dsurefire.failIfNoSpecifiedTests=false test
