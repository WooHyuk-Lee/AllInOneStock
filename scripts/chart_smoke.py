"""Loopback DEMO-only chart API contract probe; no credentials or trading writes."""
import argparse
import json
import time
from pathlib import Path
from urllib.request import urlopen
from urllib.error import HTTPError
from urllib.parse import urlparse

def run(base, output):
    parsed = urlparse(base)
    if parsed.scheme != 'http' or parsed.hostname not in {'127.0.0.1', 'localhost'} or parsed.username or parsed.path not in {'', '/'}:
        raise ValueError('Explicit loopback only')
    checks = {}
    def read(path):
        try:
            with urlopen(base + path, timeout=10) as response:
                return response.status, json.load(response)
        except HTTPError as error:
            return error.code, None
    def check(name, value):
        checks[name] = 'PASS' if value else 'FAIL'
        if not value: raise AssertionError(name)
    try:
        _, status = read('/api/stocks/market-status')
        check('isolated-demo-live-orders-off', status['mode'] == 'DEMO' and not status['liveOrdersEnabled'])
        path = '/api/market/chart?code=D00001&interval=1m&limit=120&mode=DEMO'
        code, data = read(path)
        check('public-chart-contract', code == 200 and data['status'] == 'OK' and data['source'] == 'DEMO' and bool(data['generation']))
        rows = data['bars']
        check('bounded-history-before-connection', 60 <= len(rows) <= 120 and rows[0]['time'] < int(time.time()*1000)-3600000)
        check('sorted-unique-utc-minutes', [b['time'] for b in rows] == sorted(set(b['time'] for b in rows)) and all(b['time'] % 60000 == 0 for b in rows))
        check('ohlc-valid-and-scenario-range', all(100000 <= b['low'] <= min(b['open'], b['close']) <= max(b['open'], b['close']) <= b['high'] <= 100400 for b in rows))
        check('provenance-explicit', all(b['provenance'] in {'RECORDED','SIMULATED','MIXED'} for b in rows))
        check('source-boundaries', all(b['time'] <= b['firstSourceTime'] <= b['lastSourceTime'] < b['time']+60000 for b in rows))
        _, small = read(path.replace('limit=120','limit=1'))
        check('query-limit', len(small['bars']) == 1)
        _, other = read(path.replace('D00001','D00002'))
        check('second-symbol-isolated', all(50000 <= b['low'] <= b['high'] <= 50400 for b in other['bars']))
        for name, suffix in [('unknown-symbol','code=D99999'),('live-symbol-in-demo','code=005930'),('wrong-mode','code=D00001&mode=LIVE'),('wrong-interval','code=D00001&interval=1h'),('oversized','code=D00001&limit=121'),('zero-limit','code=D00001&limit=0'),('invalid-limit','code=D00001&limit=x')]:
            check(name, read('/api/market/chart?'+suffix)[0] == 400)
        time.sleep(2)
        _, updated = read(path)
        check('recorded-live-history-advances', updated['bars'][-1]['lastSourceTime'] > rows[-1]['lastSourceTime'] and updated['generation'] == data['generation'])
        output.mkdir(parents=True, exist_ok=True)
        (output/'chart-response.json').write_text(json.dumps(updated, indent=2), encoding='utf-8')
    finally:
        output.mkdir(parents=True, exist_ok=True)
        (output/'chart-results.json').write_text(json.dumps({'checks':checks,'passed':sum(v=='PASS' for v in checks.values()),'failed':sum(v=='FAIL' for v in checks.values())},indent=2),encoding='utf-8')
    print(json.dumps({'passed':len(checks),'failed':0}))

if __name__ == '__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--base',default='http://127.0.0.1:18088')
    parser.add_argument('--output',type=Path,default=Path('artifacts/chart'))
    args=parser.parse_args();run(args.base.rstrip('/'),args.output)
