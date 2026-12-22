"""Portable, stdlib-only DEMO HTTP smoke. Only loopback, explicit DEMO, synthetic users.
No Docker name, local secret file, DB password or installed MySQL client dependency.
"""
import argparse
import concurrent.futures
import json
from pathlib import Path
import secrets
import time
from urllib.request import Request, urlopen
from urllib.error import HTTPError
from urllib.parse import urlparse

def run(base, output, resume=False):
    u = urlparse(base)
    if u.scheme != 'http' or u.hostname not in {'127.0.0.1', 'localhost'} or u.username or u.path not in {'', '/'}:
        raise ValueError('Only an explicit loopback DEMO endpoint is allowed')
    def api(path, body=None, token=None, key=None):
        headers = {'Content-Type': 'application/json'}
        if token: headers['Authorization'] = 'Bearer ' + token
        if key: headers['Idempotency-Key'] = key
        req = Request(base + path, data=None if body is None else json.dumps(body).encode(), headers=headers)
        try:
            with urlopen(req, timeout=30) as r: return r.status, r.read().decode()
        except HTTPError as e: return e.code, e.read().decode()
    checks = {}
    completed = False
    def check(name, value):
        checks[name] = 'PASS' if value else 'FAIL'
        if not value: raise AssertionError(name)
    def value(path, token=None):
        status, body = api(path, token=token)
        if status != 200: raise AssertionError('Read API failed: ' + path)
        return json.loads(body)
    state_file = output / 'restart-fixture.private.json'
    try:
        status = value('/api/stocks/market-status')
        check('explicit-demo-no-live-orders', status['mode'] == 'DEMO' and not status['liveOrdersEnabled'])
        check('dependency-health', value('/api/health') == {'status': 'UP'})
        if resume:
            fixture = json.loads(state_file.read_text())
            code, token = api('/api/auth/login', fixture['login'])
            check('restart-login', code == 200)
            check('restart-orders-preserved', value('/api/orders', token)['totalElements'] == fixture['orderCount'])
            check('restart-assets-preserved', value('/api/user/portfolio', token)['cash'] == fixture['cash'])
            check('restart-key-preserved', value('/api/orders/by-key?key=smoke-buy', token)['outcome'] == 'CONFIRMED')
            completed = True
            return checks
        login = {'email': secrets.token_hex(8) + '@demo.invalid', 'password': secrets.token_hex(16), 'nickname': 'Synthetic DEMO'}
        check('signup', api('/api/auth/signup', login)[0] == 200)
        code, token = api('/api/auth/login', login); check('login', code == 200)
        check('new-user-admin-denied', api('/api/admin/refresh-stocks', {}, token)[0] == 403)
        check('anonymous-admin-denied', api('/api/admin/refresh-stocks', {})[0] == 401)
        check('initial-cash', value('/api/user/portfolio', token)['cash'] == '50000000')
        request = {'stockCode': 'D00001', 'quantity': 2}
        check('buy', api('/api/orders/buy', request, token, 'smoke-buy')[0] == 200)
        record = value('/api/orders/by-key?key=smoke-buy', token)
        check('confirmed-lookup', record['outcome'] == 'CONFIRMED')
        check('same-key-replay', api('/api/orders/buy', request, token, 'smoke-buy')[0] == 200 and value('/api/orders', token)['totalElements'] == 1)
        check('same-key-conflict', api('/api/orders/buy', dict(request, quantity=3), token, 'smoke-buy')[0] == 409)
        before = value('/api/user/portfolio', token)['cash']
        check('zero-quantity', api('/api/orders/buy', dict(request, quantity=0), token, 'zero')[0] == 400)
        check('invalid-order-assets-unchanged', value('/api/user/portfolio', token)['cash'] == before)
        # Independent HTTP threads with the same persistent key.
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            responses = list(pool.map(lambda _: api('/api/orders/buy', dict(request, quantity=1), token, 'parallel')[0], range(4)))
        check('parallel-same-key', responses == [200]*4 and value('/api/orders', token)['totalElements'] == 2)
        check('sell', api('/api/orders/sell', dict(request, quantity=1), token, 'smoke-sell')[0] == 200)
        portfolio = value('/api/user/portfolio', token)
        check('position-consistent', portfolio['holdings'][0]['quantity'] == 2 and portfolio['complete'])
        check('legacy-user-me-compatible', value('/api/user/me', token)['balance'] == int(portfolio['cash']))
        history = value('/api/orders', token)
        expected = 50000000
        for order in history['content']: expected += int(order['totalAmount']) * (1 if order['type'] == 'SELL' else -1)
        check('cash-matches-recorded-prices', int(portfolio['cash']) == expected)
        check('pagination', len(value('/api/orders?size=1', token)['content']) == 1)
        other = dict(login, email=secrets.token_hex(8)+'@demo.invalid')
        check('second-signup', api('/api/auth/signup', other)[0] == 200)
        _, other_token = api('/api/auth/login', other)
        check('other-order-hidden', api('/api/orders/'+str(record['order']['id']), token=other_token)[0] == 404)
        check('other-key-hidden', value('/api/orders/by-key?key=smoke-buy', other_token)['outcome'] == 'NOT_FOUND_YET')
        check('other-portfolio-isolated', value('/api/user/portfolio', other_token)['cash'] == '50000000')
        # Private disposable test fixture for restart verification. Never uploaded as a CI artifact.
        output.mkdir(parents=True, exist_ok=True)
        state_file.write_text(json.dumps({'login': login, 'cash': portfolio['cash'], 'orderCount': history['totalElements']}))
        completed = True
        return checks
    finally:
        output.mkdir(parents=True, exist_ok=True)
        name = 'restart-results.json' if resume else 'smoke-results.json'
        (output / name).write_text(json.dumps({'checks': checks, 'passed': sum(v == 'PASS' for v in checks.values()),
            'failed': sum(v != 'PASS' for v in checks.values()), 'complete': completed, 'result': 'PASS' if completed else 'FAIL', 'mode': 'DEMO'}, indent=2))

if __name__ == '__main__':
    p = argparse.ArgumentParser(); p.add_argument('--base', default='http://127.0.0.1:18088')
    p.add_argument('--output', type=Path, default=Path('artifacts')); p.add_argument('--resume', action='store_true')
    a = p.parse_args(); result = run(a.base.rstrip('/'), a.output, a.resume)
    print(json.dumps({'passed': len(result), 'failed': 0, 'restart': a.resume}))
