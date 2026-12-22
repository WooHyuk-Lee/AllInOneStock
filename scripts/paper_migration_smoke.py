"""Verify fresh and populated upgrades in separate databases on the disposable CI server."""
from pathlib import Path
import hashlib
import json
import os
import subprocess
import uuid
from paper_ci import endpoint, env_file, out, project, root, sql

BASELINE_DIGESTS = {'V8__paper_positions.sql':'bd45c917cd69409522e7304876c2f88971b668557ed06e4d28b86efdd825ea47', 'V0__baseline.sql': 'ac118f4fb46f5558b629e83d9acd395fba92ce781aa0cd835746f666763ceb16', 'V1__users_role.sql': 'eb1744d2c324ecfc3c1429ebc8fd020e3f7a2826ab1142cfc247335205b549fc', 'V2__order_idempotency.sql': '342a369ba77f7615077df18dd1cbd6248af624f07c92ba030f94e17b14084a49',
    'V7__stock_catalog.sql':'2b64e834afd771ad8e116fc5375741dbedafbe73d53f0b36237bb49c798bcb48',
    'V6__order_history_index.sql':'6943b96c9a1a2f694ae60ac0894fa517e9845239c88975443e2f7b5202f4f6ed',
    'V3__paper_ledger.sql':'39ce2585b6ecf8d8ebf80e8708cebc7bb3d1445d4cf199851c4a453f1600a863',
    'V5__paper_schedule_checks.sql':'606733fbb0912da03e8e4f8118a2b05d66270cde92e67582f497fdf758ea5840',
    'V4__paper_quote_policy.sql':'54a2e05a3b7dd5e69d681e8bc1267c0c6f5b0077be5ebe03cc43704dec5138b4'}

def verify():
    endpoint()
    migration_dir = root / 'AllInOneStocks/src/main/resources/db/migration'
    for name, expected in BASELINE_DIGESTS.items():
        assert hashlib.sha256((migration_dir/name).read_bytes().replace(b'\r\n',b'\n')).hexdigest()==expected, name
    suffix=uuid.uuid4().hex[:8]
    creds=dict(l.split('=',1) for l in env_file.read_text().splitlines())
    result={}
    for baseline in (None,2,3,4,5,6,7,8,9):
        populated=baseline is not None
        schema=('fresh_' if not populated else 'upgrade_'+str(baseline)+'_')+suffix
        sql('CREATE DATABASE '+schema+"; GRANT ALL ON "+schema+".* TO 'demo'@'%';")
        env=dict(os.environ,FLYWAY_URL='jdbc:mysql://mysql:3306/'+schema+'?allowPublicKeyRetrieval=true&useSSL=false',FLYWAY_USER='demo',FLYWAY_PASSWORD=creds['MYSQL_PASSWORD'])
        cmd=['docker','run','--rm','--network',project+'_data','-v',str(migration_dir)+':/flyway/sql:ro']
        for k in ['FLYWAY_URL','FLYWAY_USER','FLYWAY_PASSWORD']:cmd+=['-e',k]
        cmd+=['redgate/flyway:11-alpine']
        def migrate(*args):
            run=subprocess.run(cmd+list(args),env=env,capture_output=True)
            if run.returncode:
                raise RuntimeError("Flyway failed during " + " ".join(args))
        data="SELECT * FROM users ORDER BY user_id;SELECT * FROM accounts ORDER BY account_id;SELECT * FROM holdings ORDER BY id;SELECT * FROM orders ORDER BY order_id;SELECT * FROM stocks ORDER BY stock_code;"
        if populated:
            migrate('-target='+str(baseline),'migrate')
            sql("""INSERT INTO users(user_id,email,nickname,password) VALUES(100,'migration@demo.invalid','fixture','disabled');
                INSERT INTO stocks VALUES('TEST','fixture','D90000');
                INSERT INTO accounts(account_id,balance,user_id) VALUES(100,49999900,100);
                INSERT INTO holdings(quantity,avg_price,user_id,stock_code) VALUES(1,100,100,'D90000');
                INSERT INTO orders(quantity,filled_quantity,price,user_id,stock_code,status,type,idempotency_key)
                VALUES(1,1,100,100,'D90000','FILLED','BUY','migration');""",schema)
            if baseline>=3:
                sql("""INSERT INTO paper_accounts VALUES('legacy',100,49999900,1,100,0);
                    INSERT INTO paper_fills(account_id,request_key,symbol,side,quantity,price,gross,fee,
                    disposed_cost,realized_delta,price_source,generation,state_version,source_time,received_at,decided_at)
                    VALUES('legacy','old','005930','BUY',1,100,100,0,0,0,'SYNTHETIC','legacy',1,1,1,1)""",schema)
                data+="SELECT * FROM paper_accounts;SELECT fill_id,account_id,HEX(request_key),symbol,side,quantity,price,gross,fee,disposed_cost,realized_delta,price_source,generation,state_version,source_time,received_at,decided_at FROM paper_fills;"
            if baseline>=4:
                sql("""INSERT INTO paper_fills(account_id,request_key,symbol,side,quantity,price,gross,fee,
                    disposed_cost,realized_delta,price_source,generation,state_version,source_time,received_at,decided_at,
                    execution_policy,feed_environment,available_quantity,market_phase,vi_state)
                    VALUES('legacy','quote','005930','SELL',1,102,102,0,100,2,'SYNTHETIC','epoch',2,2,2,2,
                    'QUOTE_SIMULATION','SYNTHETIC',12,'UNKNOWN','UNKNOWN');
                    UPDATE paper_accounts SET cash=50000002,shares=0,cost_basis=0,realized=2 WHERE account_id='legacy';
                    UPDATE paper_quote_sessions SET claimed=TRUE WHERE environment='SYNTHETIC'""",schema)
                data+="SELECT * FROM paper_fills ORDER BY fill_id;SELECT * FROM paper_quote_sessions ORDER BY environment;"
            if baseline>=8:
                sql("INSERT INTO paper_positions(account_id,symbol,shares,cost_basis,realized) VALUES('legacy','005930',0,0,2)",schema)
                data+="SELECT * FROM paper_positions ORDER BY account_id,symbol;"
            before=hashlib.sha256(sql(data,schema).encode()).hexdigest()
        if baseline == 7:
            # Simulate a committed CREATE TABLE from an interrupted migration, without touching another schema.
            v8=(migration_dir/'V8__paper_positions.sql').read_text()
            begin=v8.index('CREATE TABLE IF NOT EXISTS paper_positions')
            sql(v8[begin:v8.index(';',begin)+1],schema)
            def must_reject():
                failed=subprocess.run(cmd+['migrate'],env=env,capture_output=True)
                assert failed.returncode != 0 and b'paper_v8_guard' in failed.stdout+failed.stderr
                assert sql("SELECT COUNT(*) FROM paper_fills",schema)=='2'
                # Explicit operator repair only on this newly created synthetic schema.
                migrate('repair')
            sql("UPDATE paper_accounts SET cash=cash+1 WHERE account_id='legacy'",schema)
            must_reject()
            assert sql("SELECT COUNT(*) FROM paper_positions",schema)=='0'
            sql("UPDATE paper_accounts SET cash=cash-1 WHERE account_id='legacy'",schema)
            sql("INSERT INTO paper_positions VALUES('legacy','005930',0,0,3)",schema)
            must_reject()
            assert sql("SELECT realized FROM paper_positions WHERE account_id='legacy'",schema)=='3'
            sql("UPDATE paper_positions SET realized=2 WHERE account_id='legacy'",schema)
            result['v8-interruption']={'sourceMismatchRejected':True,'partialBackfillMismatchRejected':True,
                                      'operatorRestoredSyntheticState':True,'fillsPreserved':2}
        migrate('migrate');migrate('validate');migrate('migrate')
        versions=sql("SELECT version FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank",schema).splitlines()
        assert versions==[str(i) for i in range(11)]
        assert sql('SELECT COUNT(*) FROM paper_restriction_events',schema)=='0'
        assert sql('SELECT COUNT(*) FROM paper_provider_budget',schema)=='0'
        assert sql('SELECT revision,outcome FROM stock_catalog_state WHERE id=1',schema)=='0\tEMPTY'
        assert sql('SELECT COUNT(*) FROM stock_catalog',schema)=='0'
        assert sql("SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='orders' AND index_name='ix_orders_owner_type_seq'",schema)=='user_id,type,order_id'
        assert int(sql('SELECT COUNT(*) FROM paper_accounts',schema))==int(populated and baseline>=3)
        if populated and baseline>=3:
            assert sql("SELECT COUNT(*) FROM paper_fills WHERE execution_policy IS NULL AND feed_environment IS NULL AND available_quantity IS NULL AND market_phase IS NULL AND vi_state IS NULL",schema)=='1'
        constraints = sql("SELECT table_name,constraint_type FROM information_schema.table_constraints WHERE table_schema=DATABASE() AND table_name IN ('paper_accounts','paper_fills')",schema).splitlines()
        for table in ('paper_accounts','paper_fills'):
            for kind in ('PRIMARY KEY','FOREIGN KEY','UNIQUE','CHECK'):
                assert table+'\t'+kind in constraints,(table,kind)
        for kind in ('PRIMARY KEY','UNIQUE','FOREIGN KEY','CHECK'):
            assert kind in sql("SELECT constraint_type FROM information_schema.table_constraints WHERE table_schema=DATABASE() AND table_name='paper_schedule_checks'",schema).splitlines()
        assert sql("SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='paper_schedule_checks' AND index_name='ix_paper_schedule_scope'",schema)=='environment,market,trade_day,resolved_by,outcome'
        if populated:assert before==hashlib.sha256(sql(data,schema).encode()).hexdigest()
        if populated and baseline>=3:
            assert sql("SELECT COUNT(*) FROM paper_positions p JOIN paper_accounts a ON a.account_id=p.account_id WHERE p.symbol='005930' AND p.shares=a.shares AND p.cost_basis=a.cost_basis AND p.realized=a.realized",schema)=='1'
        label='fresh' if not populated else 'upgrade' if baseline==2 else f'upgrade-v{baseline}'
        result[label]={'versions':versions,'repeat':'no pending migrations','preexistingRowsCompared':populated}
    (out/'migration.json').write_text(json.dumps(result,indent=2));print(result)
if __name__=='__main__':verify()
