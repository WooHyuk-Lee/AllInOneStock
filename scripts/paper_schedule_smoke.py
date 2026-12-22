"""Synthetic KRX calendar conflicts on the isolated MySQL stack, across real JVM restarts."""
import hashlib
import json
import sys
import time
import uuid
import concurrent.futures as futures
import subprocess

import paper_smoke as smoke
from paper_ci import container, out, sql, record, inspect

def main(stage):
    smoke.policy='QUOTE_SIMULATION'
    prior=json.loads((out/'quote-restart.private.json').read_text())
    status,token=smoke.api('POST','auth/login',prior['login'])
    assert status==200
    account=str(uuid.UUID(prior['id']))
    path=out/'schedule-context.private.json'
    context={} if stage=='lock' else json.loads(path.read_text())
    results=out/'schedule-results.json'
    checks={} if stage=='lock' else json.loads(results.read_text())
    def check(name,good):record(results.name,checks,stage+'-'+name,good)
    def ledger():
        rows=sql("SELECT * FROM paper_fills WHERE account_id='"+account+"' ORDER BY fill_id")
        return hashlib.sha256((smoke.state(account)+'\n'+rows).encode()).hexdigest()
    def admission(key,side='BUY'):
        code,body=smoke.send(token,account,key,side)
        return (code,body.get('code'))
    def conflict():smoke.set_market(token,opening='CLOSED',expect='SCHEDULE_CONFLICT')
    def invariant():
        for side in ('BUY','SELL'):
            check('blocked-'+side,admission(stage+side,side)==(422,'SCHEDULE_CONFLICT') and ledger()==context['ledger'])
        check('recover',smoke.send(token,account,'lost')[1]==prior['fill'] and ledger()==context['ledger'])
        check('different-input',smoke.send(token,account,'lost',qty=2)[0]==409 and ledger()==context['ledger'])
        check('db-conflict',int(sql("SELECT COUNT(*) FROM paper_schedule_checks WHERE environment='SYNTHETIC' AND market='KRX' AND trade_day='2026-11-25' AND outcome='CONFLICT' AND resolved_by IS NULL"))>0)

    if stage=='lock':
        smoke.set_market(token)
        context['ledger']=ledger()
        proc=subprocess.Popen(['docker','exec','-i',container,'sh','-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -NB --unbuffered allinone_demo'],
            stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
        try:
            proc.stdin.write("START TRANSACTION; SELECT account_id FROM paper_accounts WHERE account_id='"+account+"' FOR UPDATE;\n")
            proc.stdin.flush()
            assert proc.stdout.readline().strip()==account
            with futures.ThreadPoolExecutor(max_workers=1) as pool:
                request=pool.submit(admission,'inflight')
                try:
                    for _ in range(40):
                        if int(sql("SELECT COUNT(*) FROM performance_schema.data_lock_waits")):break
                        time.sleep(.1)
                    else:raise AssertionError("missing InnoDB lock wait")
                    conflict()
                    check('wait-observed',not request.done())
                finally:
                    proc.stdin.write('COMMIT;\n');proc.stdin.flush()
                check('post-lock-decision',request.result(timeout=30)==(422,'SCHEDULE_CONFLICT') and ledger()==context['ledger'])
        finally:
            proc.stdin.close();proc.wait(timeout=8)
        smoke.set_market(token,'DISCONNECTED',expect='DISCONNECTED')
        smoke.set_market(token,epoch='after-disconnect',expect='SCHEDULE_CONFLICT')
    else:
        smoke.set_market(token,epoch=stage,expect='SCHEDULE_CONFLICT')
        check('new-backend-process',context['started']!=inspect('backend')['State']['StartedAt'])
        check('same-volume',context['volume']==next(m['Name'] for m in inspect('mysql')['Mounts'] if m['Destination']=='/var/lib/mysql'))
        check('new-generation',smoke.quote(token)['evidence']['generation']!=context['generation'])
    invariant()
    if stage=='restart-two':
        smoke.policy='STRICT_MARKET'
        smoke.set_market(token,expect='SCHEDULE_CONFLICT')
        check('strict-block',admission('strict')==(422,'SCHEDULE_CONFLICT') and ledger()==context['ledger'])
        smoke.policy='QUOTE_SIMULATION'
        smoke.set_market(token,opening='INCOMPLETE',expect='SCHEDULE_CONFLICT')
        check('partial-page-keeps-veto',ledger()==context['ledger'] and admission('partial')==(422,'SCHEDULE_CONFLICT'))
        smoke.set_market(token,'VI',opening='OPEN',expect='VI')
        check('calendar-resolved',sql("SELECT COUNT(*) FROM paper_schedule_checks WHERE outcome='CONFLICT' AND resolved_by IS NULL")=='0')
        check('resolution-evidence',int(sql("SELECT COUNT(*) FROM paper_schedule_checks c JOIN paper_schedule_checks r ON c.resolved_by=r.check_id WHERE c.outcome='CONFLICT' AND r.outcome='AGREED' AND r.trade_day=c.trade_day AND r.environment=c.environment AND r.market=c.market AND c.resolved_at IS NOT NULL"))>0)
        check('vi-independent',admission('held-vi')==(422,'VI') and ledger()==context['ledger'])
        smoke.set_market(token)
        check('safe-buy',smoke.send(token,account,'resolved-buy')[0]==200)
        check('safe-sell',smoke.send(token,account,'resolved-sell','SELL')[0]==200)
    context.update(started=inspect('backend')['State']['StartedAt'],generation=smoke.quote(token)['evidence']['generation'],
        volume=next(m['Name'] for m in inspect('mysql')['Mounts'] if m['Destination']=='/var/lib/mysql'))
    path.write_text(json.dumps(context))
    print(stage,len(checks),'cumulative checks PASS')

if __name__=='__main__':
    if sys.argv[1:] not in (['lock'],['restart-one'],['restart-two']):raise SystemExit('Expected schedule test stage')
    main(sys.argv[1])
