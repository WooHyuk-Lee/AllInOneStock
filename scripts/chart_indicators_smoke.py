"""Read-only indicator contract checks against an explicitly isolated DEMO instance."""
import argparse
import json
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo
from urllib.request import urlopen
from urllib.error import HTTPError

def minute_contract(status, data, diagnostic):
    """The seeded, continuously ticking DEMO covers every bucket through its last tick."""
    data = data if isinstance(data, dict) else {}
    bars = data.get('bars')
    bars = bars if isinstance(bars, list) else []
    def integer(value):
        return value if type(value) is int else None
    def field(bar, key):
        return integer(bar.get(key)) if isinstance(bar, dict) else None
    now = integer(data.get('asOf'))
    times = [field(bar, 'time') for bar in bars]
    tick = field(bars[-1], 'lastSourceTime') if bars else None
    diagnostic.update(httpStatus=status, requestedInterval='default:1m', requestedLimit='default:120',
                      actualInterval=data.get('interval') if data.get('interval') in ('1m', '1d') else 'UNKNOWN',
                      count=len(bars), first=times[0] if times else None, last=times[-1] if times else None,
                      asOf=now, lastTick=tick, contract='rolling 120 UTC minutes through last fresh fixture tick')
    if status != 200 or data.get('interval') != '1m' or data.get('status') != 'OK':
        return 'HTTP, interval or status'
    if now is None or tick is None or not 0 <= now - tick <= 20000:
        return 'missing or stale fixture tick'
    first = (now // 60000 - 119) * 60000
    expected = range(first, tick // 60000 * 60000 + 1, 60000)
    if times != list(expected):
        return 'exact ordered fixture buckets within server time window'
    return None

def run(base, output):
    checks = {}
    diagnostic = {'test': 'legacy-default-1m-120'}
    def read(path):
        try:
            with urlopen(base + path, timeout=10) as response:
                return response.status, json.load(response)
        except HTTPError as e:
            return e.code, None
    def check(name, ok):
        checks[name] = 'PASS' if ok else 'FAIL'
        if not ok: raise AssertionError(name)
    try:
        _, status = read('/api/stocks/market-status')
        check('demo-and-live-orders-off', status['mode'] == 'DEMO' and not status['liveOrdersEnabled'])
        path = '/api/market/chart?code=D00001&interval=1d&limit=240&mode=DEMO'
        code, data = read(path)
        check('daily-api', code == 200 and data['interval'] == '1d' and data['status'] == 'OK')
        bars = data['bars']
        check('warmup-for-visible-sma120', 239 <= len(bars) <= 240)
        check('sorted-unique', [b['time'] for b in bars] == sorted(set(b['time'] for b in bars)))
        zone = ZoneInfo('Asia/Seoul')
        check('seoul-midnight-weekdays', all((d := datetime.fromtimestamp(b['time']/1000, zone)).hour == 0 and d.minute == 0 and d.weekday() < 5 for b in bars))
        check('explicit-virtual-calendar', data['calendar'] == 'VIRTUAL_MON_FRI_NO_KRX_HOLIDAYS')
        check('ohlc-valid-and-compatible-prices', all(100000 <= b['low'] <= min(b['open'], b['close']) <= max(b['open'], b['close']) <= b['high'] <= 100400 for b in bars))
        check('synthetic-volume-nonnegative', all(isinstance(b['volume'], int) and b['volume'] >= 0 and b['volumeProvenance'] == 'SIMULATED' for b in bars))
        check('volume-not-exchange-claim', data['volumeSemantics'] == 'SIMULATED_INTERVAL_TOTAL')
        today = datetime.now(zone).date()
        check('completed-versus-provisional', all(b['complete'] == (datetime.fromtimestamp(b['time']/1000,zone).date() < today) for b in bars))
        check('source-time-in-day', all(b['time'] <= b['firstSourceTime'] <= b['lastSourceTime'] < b['time']+86400000 for b in bars))
        check('provenance-separate', all(b['provenance'] in {'SIMULATED','RECORDED','MIXED'} for b in bars))
        _, again = read(path)
        check('completed-history-reproducible', [b for b in bars if b['complete']] == [b for b in again['bars'] if b['complete']])
        _, other = read(path.replace('D00001','D00002'))
        check('other-symbol-isolated', all(50000 <= b['low'] <= b['high'] <= 50400 for b in other['bars']))
        status, default = read('/api/market/chart?code=D00001')
        diagnostic['failedAssertion'] = minute_contract(status, default, diagnostic)
        check('legacy-default-1m-120', diagnostic['failedAssertion'] is None)
        check('minute-volume-provided', all(b['volume'] >= 0 and b['volumeProvenance']=='SIMULATED' for b in default['bars']))
        for name, query in [('daily-limit','interval=1d&limit=241'),('minute-limit','interval=1m&limit=121'),('bad-interval','interval=1h'),('zero-limit','interval=1d&limit=0')]:
            check(name, read('/api/market/chart?code=D00001&'+query)[0] == 400)
    finally:
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(json.dumps({'minuteDiagnostic':diagnostic,'checks':checks,'passed':sum(v=='PASS' for v in checks.values()),'failed':sum(v=='FAIL' for v in checks.values())},indent=2))
    print(json.dumps({'passed':len(checks),'failed':0}))

if __name__ == '__main__':
    p=argparse.ArgumentParser();p.add_argument('--base',default='http://127.0.0.1:18089');p.add_argument('--output',type=Path,default=Path('artifacts/indicators-results.json'))
    args=p.parse_args();run(args.base.rstrip('/'),args.output)
