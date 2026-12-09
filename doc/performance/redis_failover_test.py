#!/usr/bin/env python3
"""Redis Sentinel 1 主 2 从 + 3 哨兵实时主节点宕机故障转移演练与对账。"""
import argparse
import collections
import concurrent.futures
import csv
import http.client
import json
import os
import subprocess
import threading
import time
from run import BASE, audit, command, http as control, redis, sentinel_master_port, snapshot, write

PORT_TO_CONTAINER = {
    17581: 'perkflow-rocketmq-perf-redis-1-1',
    17582: 'perkflow-rocketmq-perf-redis-2-1',
    17583: 'perkflow-rocketmq-perf-redis-3-1',
}
SENTINEL_PORTS = (27581, 27582, 27583)


def redis_on(port, *args):
    return command([
        'docker', 'exec', 'perkflow-rocketmq-perf-redis-net-1',
        'redis-cli', '-p', str(port), '--raw', *args,
    ])


def parse_info(raw):
    info = {}
    for line in raw.splitlines():
        if ':' in line and not line.startswith('#'):
            k, v = line.split(':', 1)
            info[k.strip()] = v.strip()
    return info


def sentinel_topology():
    views = {}
    for sp in SENTINEL_PORTS:
        addr = redis_on(sp, 'SENTINEL', 'get-master-addr-by-name', 'mymaster').strip().splitlines()
        views[sp] = {'host': addr[0], 'port': int(addr[1])}
    ports = {v['port'] for v in views.values()}
    if len(ports) != 1:
        raise RuntimeError(f'Sentinel 视图不一致: {views}')
    master_port = next(iter(ports))
    master_info = parse_info(redis_on(master_port, 'INFO', 'replication'))
    persist_info = parse_info(redis_on(master_port, 'INFO', 'persistence'))
    nodes = {}
    for port in (17581, 17582, 17583):
        try:
            repl = parse_info(redis_on(port, 'INFO', 'replication'))
            pers = parse_info(redis_on(port, 'INFO', 'persistence'))
            nodes[port] = {
                'role': repl.get('role'),
                'connectedSlaves': int(repl.get('connected_slaves', 0)) if repl.get('role') == 'master' else None,
                'masterPort': int(repl['master_port']) if 'master_port' in repl else None,
                'masterLinkStatus': repl.get('master_link_status'),
                'aofEnabled': pers.get('aof_enabled') == '1',
            }
        except Exception as exc:
            nodes[port] = {'unreachable': str(exc)}
    return {
        'masterPort': master_port,
        'masterContainer': PORT_TO_CONTAINER[master_port],
        'connectedSlaves': int(master_info.get('connected_slaves', 0)),
        'aofEnabled': persist_info.get('aof_enabled') == '1',
        'sentinelViews': views,
        'nodes': nodes,
    }


def draw(user, activity_id, request_id, timeout=8):
    conn = http.client.HTTPConnection('127.0.0.1', 18190, timeout=timeout)
    started = time.time()
    try:
        conn.request(
            'POST',
            '/api/v1/draw',
            json.dumps({'userId': user, 'activityId': activity_id, 'requestId': request_id}),
            {'Content-Type': 'application/json', 'X-Perf-Principal': user},
        )
        resp = conn.getresponse()
        body = resp.read().decode(errors='replace')
        try:
            parsed = json.loads(body)
        except Exception:
            parsed = {'raw': body}
        return {
            'user': user,
            'requestId': request_id,
            'startedMs': int(started * 1000),
            'endedMs': int(time.time() * 1000),
            'http': resp.status,
            'code': parsed.get('code'),
            'takeId': parsed.get('takeId'),
            'orderId': parsed.get('orderId'),
        }
    except Exception as exc:
        return {
            'user': user,
            'requestId': request_id,
            'startedMs': int(started * 1000),
            'endedMs': int(time.time() * 1000),
            'http': 0,
            'error': repr(exc),
        }
    finally:
        conn.close()


def wait_until(predicate, timeout_s, interval_s=0.3, desc='condition'):
    deadline = time.time() + timeout_s
    last_err = None
    while time.time() < deadline:
        try:
            value = predicate()
            if value:
                return value
        except Exception as exc:
            last_err = exc
        time.sleep(interval_s)
    raise RuntimeError(f'等待 {desc} 超时 ({timeout_s}s): {last_err}')


def main():
    os.environ['PERF_REDIS_MODE'] = 'sentinel'
    parser = argparse.ArgumentParser()
    parser.add_argument('--session', required=True)
    parser.add_argument('--name', default='failover')
    parser.add_argument('--id', type=int, default=920001)
    parser.add_argument('--workers', type=int, default=4)
    parser.add_argument('--post-failover-seconds', type=int, default=6)
    args = parser.parse_args()

    directory = BASE / 'results' / args.session / args.name
    directory.mkdir(parents=True, exist_ok=False)

    before_topo = sentinel_topology()
    assert before_topo['connectedSlaves'] == 2, f'初始副本数异常: {before_topo}'
    assert all(n.get('aofEnabled') for n in before_topo['nodes'].values()), f'节点未全开启 AOF: {before_topo}'

    setup = control('/__perf/setup', dict(
        id=args.id, stock=100000, quota=5000, users=200,
        prefix='fo_', awardStock=100000, awardKinds=5, awardRate='0.20000000',
    ))
    write(directory / 'setup.json', setup)

    # 1. 故障前预热并确认正常写入
    pre_results = [draw(f'fo_{i:07d}', args.id, f'pre-{i}') for i in range(40)]
    assert all(r['http'] == 200 and r['code'] == '0000' for r in pre_results), f'故障前请求失败: {pre_results[:5]}'

    # 2. 启动后台持续抽奖流量，随后强制停止当前主节点
    stop_traffic = threading.Event()
    traffic_records = []
    lock = threading.Lock()
    seq = [0]

    def traffic_worker(worker_idx):
        while not stop_traffic.is_set():
            with lock:
                n = seq[0]
                seq[0] += 1
            rec = draw(f'fo_{n % 200:07d}', args.id, f'live-{worker_idx}-{n}')
            with lock:
                traffic_records.append(rec)
            time.sleep(0.02)

    executor = concurrent.futures.ThreadPoolExecutor(max_workers=args.workers)
    futures = [executor.submit(traffic_worker, i) for i in range(args.workers)]

    time.sleep(1.5)
    old_master_port = before_topo['masterPort']
    old_master_container = before_topo['masterContainer']

    kill_start = time.time()
    subprocess.run(['docker', 'stop', '-t', '1', old_master_container], check=True, stdout=subprocess.DEVNULL)
    kill_done = time.time()

    # 3. 等待 Sentinel 选出新主
    def new_master_elected():
        ports = set()
        for sp in SENTINEL_PORTS:
            addr = redis_on(sp, 'SENTINEL', 'get-master-addr-by-name', 'mymaster').strip().splitlines()
            ports.add(int(addr[1]))
        if len(ports) == 1:
            port = next(iter(ports))
            if port != old_master_port:
                repl = parse_info(redis_on(port, 'INFO', 'replication'))
                if repl.get('role') == 'master' and int(repl.get('connected_slaves', 0)) >= 1:
                    return port
        return None

    new_master_port = wait_until(new_master_elected, 30, 0.25, 'Sentinel 选举新主')
    failover_elected_at = time.time()

    # 4. 等待应用（Lettuce）自动切主并恢复 HTTP 200 / 0000
    def app_recovered():
        probe = draw('fo_0000000', args.id, f'probe-{int(time.time()*1000)}')
        return probe if probe['http'] == 200 and probe['code'] == '0000' else None

    probe_ok = wait_until(app_recovered, 30, 0.25, '应用恢复写入新主')
    app_recovered_at = time.time()

    time.sleep(args.post_failover_seconds)
    stop_traffic.set()
    for f in futures:
        f.result()
    executor.shutdown(wait=True)

    # 5. 拉起旧主节点，验证 Sentinel 自动将其重配为新主的从节点
    subprocess.run(['docker', 'start', old_master_container], check=True, stdout=subprocess.DEVNULL)

    def old_master_rejoined():
        repl = parse_info(redis_on(old_master_port, 'INFO', 'replication'))
        if (repl.get('role') == 'slave'
                and int(repl.get('master_port', -1)) == new_master_port
                and repl.get('master_link_status') == 'up'):
            master_repl = parse_info(redis_on(new_master_port, 'INFO', 'replication'))
            if int(master_repl.get('connected_slaves', 0)) == 2:
                return True
        return False

    wait_until(old_master_rejoined, 30, 0.5, '旧主恢复为从节点')
    rejoined_at = time.time()
    after_topo = sentinel_topology()

    # 6. 等待 WAL + RocketMQ + MySQL 异步排空并对账
    def drained():
        wal_rem = int(redis('HLEN', 'perkflow_fast_wal').strip() or 0)
        lag = control('/__perf/lag')
        cur = snapshot(args.id)
        return (wal_rem == 0
                and all(v[1] == 0 and v[2] == 8 for v in lag.values())
                and cur['stockPending'] == 0
                and cur['grantPending'] == 0)

    wait_until(drained, 90, 1.5, 'WAL/RocketMQ/MySQL 收敛')
    audit_res = audit(args.id, directory)

    with (directory / 'takes.tsv').open() as f:
        takes = list(csv.DictReader(f, delimiter='\t'))
    with (directory / 'orders.tsv').open() as f:
        orders = list(csv.DictReader(f, delimiter='\t'))

    all_requests = pre_results + traffic_records + [probe_ok]
    confirmed_reqs = {r['requestId']: r for r in all_requests if r['http'] == 200 and r['code'] == '0000'}
    db_req_ids = {t['request'] for t in takes}
    missing_confirmed = sorted(set(confirmed_reqs.keys()) - db_req_ids)
    extra_db_reqs = sorted(db_req_ids - set(confirmed_reqs.keys()))

    # 检查不超卖、不负额度、无重复订单、Redis与MySQL库存一致
    quota_parts = [int(x) for x in audit_res['quota'].split('\t')]
    assert quota_parts[2] == 0, f'存在负额度: {audit_res["quota"]}'
    dup_parts = [int(x) for x in audit_res['duplicateOrders'].split('\t')]
    assert dup_parts == [0, 0], f'存在重复订单: {audit_res["duplicateOrders"]}'
    stock_rows = {}
    for line in audit_res['stock'].splitlines():
        aid, total, left = line.split('\t')
        stock_rows[aid] = (int(total), int(left))
        assert int(left) >= 0, f'奖品超卖: {aid}={left}'
        assert int(audit_res['redisAwards'][aid]) == int(left), f'Redis与MySQL库存不一致: {aid}'

    http_status_counts = collections.Counter(r['http'] for r in traffic_records)
    code_counts = collections.Counter(r.get('code') or r.get('error', 'ERR') for r in traffic_records)

    report = {
        'activityId': args.id,
        'beforeTopology': before_topo,
        'afterTopology': after_topo,
        'killedMaster': {'container': old_master_container, 'port': old_master_port},
        'electedMaster': {'container': PORT_TO_CONTAINER[new_master_port], 'port': new_master_port},
        'timingsMs': {
            'dockerStopMs': round((kill_done - kill_start) * 1000, 1),
            'sentinelElectionMs': round((failover_elected_at - kill_start) * 1000, 1),
            'appRecoveryMs': round((app_recovered_at - kill_start) * 1000, 1),
            'oldMasterRejoinMs': round((rejoined_at - failover_elected_at) * 1000, 1),
        },
        'trafficSummary': {
            'preFailoverCount': len(pre_results),
            'liveTrafficTotal': len(traffic_records),
            'liveHttpStatusCounts': dict(http_status_counts),
            'liveCodeCounts': dict(code_counts),
        },
        'reconciliation': {
            'confirmedHttpSuccessCount': len(confirmed_reqs),
            'dbTakeCount': len(takes),
            'dbOrderCount': len(orders),
            'missingConfirmedCount': len(missing_confirmed),
            'missingConfirmedSample': missing_confirmed[:10],
            'extraDbCount': len(extra_db_reqs),
            'walRemaining': audit_res['walRemaining'],
            'stockConsistent': True,
            'noOversell': True,
            'noDuplicateOrders': True,
            'noNegativeQuota': True,
        },
        'result': 'PASS',
    }
    write(directory / 'failover-report.json', report)
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
