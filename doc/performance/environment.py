#!/usr/bin/env python3
"""只操作经过 Docker 项目、服务和端口确认的专用压测实例。"""
import json
import os
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]


def compose_cmd(sentinel=False):
    filename = 'compose-redis-sentinel.yml' if sentinel else 'compose-rocketmq.yml'
    return ['docker', 'compose', '-p', 'perkflow-rocketmq-perf', '-f', str(ROOT / 'doc/performance' / filename)]


COMPOSE = compose_cmd(os.environ.get('PERF_REDIS_MODE') == 'sentinel')

def verify():
    # 以 Docker 容器标签和实际绑定端口确定身份，不能只凭数据库名判断环境。
    info = json.loads(subprocess.check_output(['docker', 'inspect', 'perkflow-rocketmq-perf-mysql-1']))[0]
    labels = info['Config']['Labels']
    binding = info['HostConfig']['PortBindings']['3306/tcp'][0]
    assert labels['com.docker.compose.project'] == 'perkflow-rocketmq-perf'
    assert labels['com.docker.compose.service'] == 'mysql'
    assert binding == {'HostIp': '127.0.0.1', 'HostPort': '13349'}

def sql(query):
    verify()
    process = subprocess.run(['docker', 'exec', '-i', 'perkflow-rocketmq-perf-mysql-1', 'mysql', '-uroot', '-pperf-only', '-N', '-B'], input=query.encode(), capture_output=True)
    if process.returncode:
        # SQL 失败必须带原始诊断抛出；正常客户端密码提示不混入测量输出。
        raise RuntimeError(process.stderr.decode())
    return process.stdout.decode()

def initialize():
    # 完整业务 Schema 自带七张业务表、补偿索引与请求唯一约束。
    assert sql("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name IN ('perkflow','perkflow_01','perkflow_02');").strip() == '0', '初始化需要全新专用实例；已有结果须先保存'
    sql((ROOT / 'docs/sql/perkflow-schema.sql').read_text())


if __name__ == '__main__':
    args = sys.argv[1:]
    sentinel = os.environ.get('PERF_REDIS_MODE') == 'sentinel'
    if '--sentinel' in args:
        sentinel = True
        args = [a for a in args if a != '--sentinel']
    cmd = compose_cmd(sentinel)
    action = args[0]
    if action == 'up':
        subprocess.run(cmd + ['up', '-d', '--wait'], check=True)
    elif action == 'init':
        initialize()
    elif action == 'stop':
        verify()
        # 真实数据量下默认关闭宽限曾导致 MySQL 被 SIGKILL；给予持久化关闭足够时间。
        subprocess.run(cmd + ['stop', '--timeout', '60'], check=True)
    elif action == 'clean':
        # down -v 只针对此专用项目；保留仓库中的全部原始结果。
        verify()
        subprocess.run(cmd + ['down', '-v'], check=True)
    else:
        raise ValueError(action)
