"""Exercise symbol-bound PAPER settlement only in a disposable, network-isolated fixture stack."""
import concurrent.futures as futures
import hashlib
import json
import math
import os
import statistics
import subprocess
import time
import uuid

import paper_smoke as single
from paper_ci import container, endpoint, inspect, out, project, sql

PRIMARY = "005930"
SECOND = "000660"
results = {}


def check(name, condition):
    results[name] = bool(condition)
    (out / "multi-checks.json").write_text(json.dumps(results, indent=2))
    if not condition:
        raise AssertionError(name)


def configure(token, policy="STRICT_MARKET", **extra):
    options = dict(state="NORMAL", epoch="multi", policy=policy, control=uuid.uuid4().hex)
    options.update(extra)
    target = out / "controls/market.properties"
    tmp = target.with_suffix(".next")
    tmp.write_text("".join(f"{k}={v}\n" for k, v in options.items()))
    for i in range(40):
        try:
            tmp.replace(target)
            break
        except PermissionError:
            if i == 39:
                raise
            time.sleep(.025)
    for _ in range(100):
        if single.api("GET", "paper/fixture-control", token=token)[1].get("id") == options["control"]:
            return
        time.sleep(.08)
    raise AssertionError("Fixture did not acknowledge controls")


def order(actor, key, symbol, qty=1, side="BUY"):
    token, account = actor
    return single.api("POST", f"paper/accounts/{account}/orders",
                      dict(symbol=symbol, side=side, quantity=qty), token, key)


def actor():
    _, token = single.user()
    return token, single.issue(token)


def state(account):
    uuid.UUID(account)
    scope = f" WHERE account_id='{account}'"
    return sql("SELECT cash,shares,cost_basis,realized FROM paper_accounts"+scope+
               "; SELECT symbol,shares,cost_basis,realized FROM paper_positions"+scope+" ORDER BY symbol;"+
               "SELECT fill_id,HEX(request_key),symbol,side,quantity,price,gross,fee,disposed_cost,realized_delta FROM paper_fills"+scope+" ORDER BY fill_id")


def reconcile(account):
    scope = f" WHERE account_id='{uuid.UUID(account)}'"
    cash, positions = 50_000_000, {}
    ledger = sql("SELECT symbol,side,quantity,price,fee,disposed_cost,realized_delta FROM paper_fills"+scope+" ORDER BY fill_id")
    for line in ledger.splitlines():
        code, side, *numbers = line.split("\t")
        qty, price, fee, disposed, delta = map(int, numbers)
        shares, cost, realized = positions.get(code, (0, 0, 0))
        if side == "BUY":
            assert (disposed, delta) == (0, 0)
            cash -= qty*price+fee
            positions[code] = (shares+qty, cost+qty*price+fee, realized)
        else:
            assert side=="SELL" and shares>=qty and disposed==cost*qty//shares
            assert delta==qty*price-fee-disposed
            cash += qty*price-fee
            positions[code] = (shares-qty, cost-disposed, realized+delta)
        assert cash>=0
    expected = "\n".join("\t".join(map(str,(k,*positions[k]))) for k in sorted(positions))
    assert sql("SELECT symbol,shares,cost_basis,realized FROM paper_positions"+scope+" ORDER BY symbol")==expected
    assert sql("SELECT cash,shares,cost_basis,realized FROM paper_accounts"+scope)=="\t".join(map(str,(cash,*positions.get(PRIMARY,(0,0,0)))))
    return cash, positions


def wait_locked(owner, advance):
    with subprocess.Popen(["docker","exec","-i",container,"sh","-c",
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -NB --unbuffered allinone_demo'],
            stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True) as db:
        try:
            db.stdin.write(f"START TRANSACTION; SELECT account_id FROM paper_accounts WHERE account_id='{uuid.UUID(owner)}' FOR UPDATE;\n")
            db.stdin.flush()
            assert db.stdout.readline().strip()==owner
            with futures.ThreadPoolExecutor(1) as pool:
                job=pool.submit(advance[0])
                try:
                    for _ in range(35):
                        if int(sql("SELECT COUNT(*) FROM performance_schema.data_lock_waits")):
                            break
                        time.sleep(.06)
                    else:
                        raise AssertionError("No InnoDB wait observed")
                    advance[1]()
                finally:
                    db.stdin.write("COMMIT;\n")
                    db.stdin.flush()
                return job.result(timeout=25)
        finally:
            db.stdin.close()


def counters():
    counts = {k:int(v) for k,v in (line.split("\t") for line in sql(
        "SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_row_lock_waits','Innodb_row_lock_time','Innodb_deadlocks','Questions')").splitlines())}


    counts["Innodb_deadlocks"]=int(sql("SELECT COUNT FROM information_schema.innodb_metrics WHERE NAME='lock_deadlocks'"))
    return counts


def performance(users, n=48):
    started=time.perf_counter()
    def submit(i):
        then=time.perf_counter()
        status,_=order(users[i%len(users)],"bench-"+str(i),[PRIMARY,SECOND][i%2])
        return status,(time.perf_counter()-then)*1000
    before=counters()
    with futures.ThreadPoolExecutor(8) as pool:
        measured=list(pool.map(submit,range(n)))
    elapsed=time.perf_counter()-started
    after=counters()
    ordered=sorted(t for _,t in measured)
    for _,account in users:
        reconcile(account)
    return dict(requests=n,workers=8,accounts=len(users),success=sum(s==200 for s,_ in measured),
                elapsedSeconds=round(elapsed,4),ordersPerSecond=round(n/elapsed,2),
                milliseconds={f"p{p}":round(ordered[math.ceil(n*p/100)-1],3) for p in (50,95,99)},
                serverCounterDelta={k:after[k]-v for k,v in before.items()})


def seed_empty_catalog():
    assert sql("SELECT COUNT(*) FROM stock_catalog") == "0"
    assert sql("SELECT revision FROM stock_catalog_state WHERE id=1") == "0"
    sql("""START TRANSACTION;
        INSERT INTO stock_catalog (code,isin,name,search_name,initials,market,product,raw_group,etp,spac,preferred,active,last_seen_revision)
        VALUES ('005930','KR7000000001','Fixture A','FIXTURE A','A','KOSPI','COMMON','ST','','N','0',1,1),
               ('000660','KR7000000002','Fixture B','FIXTURE B','B','KOSPI','COMMON','ST','','N','0',1,1);
        UPDATE stock_catalog_state SET revision=1,outcome='APPLIED',kospi_count=2 WHERE id=1;
        COMMIT;""")


def run():
    endpoint()
    assert single.api("GET","service")[1]=={"mode":"PAPER","source":"SYNTHETIC"}
    backend=inspect("backend")
    assert all(json.loads(subprocess.check_output(["docker","network","inspect",n]))[0]["Internal"]
               for n in backend["NetworkSettings"]["Networks"])
    assert not any("/run/secrets" in m["Destination"] for m in backend["Mounts"])
    if os.environ.get("PAPER_SEED_EMPTY_CATALOG") == "true":
        seed_empty_catalog()
    a,b=actor(),actor()
    configure(a[0],**{"000660.ask":1001,"000660.bid":999,"000660.mark":1005})
    first=order(a,"alpha",PRIMARY,2)
    sec=order(a,"beta",SECOND,2)
    check("two-symbol-authority",first[0]==sec[0]==200 and int(first[1]["price"])==70000 and int(sec[1]["price"])==1001)
    configure(a[0],**{"000660.ask":1002,"000660.bid":999,"000660.mark":1005})
    check("additional-buy",order(a,"beta-more",SECOND)[0]==200)
    configure(a[0],**{"000660.ask":1006,"000660.bid":1004,"000660.mark":1005})
    sale=order(a,"part",SECOND,1,"SELL")
    check("integer-cost-partial",sale[0]==200 and sale[1]["disposedCost"]=="1001" and sale[1]["realizedDelta"]=="3")
    cash,positions=reconcile(a[1]);snapshot=single.account(a[0])
    check("per-symbol-valuation",positions[SECOND]==(2,2003,3) and snapshot["totals"]["realized"]=="3"
          and snapshot["totalAssets"]==str(cash+140000+2010) and len(snapshot["positions"])==2)
    before=state(a[1])
    for name,args in [("cross-symbol-key",("beta",PRIMARY,2,"BUY")),("different-side",("beta",SECOND,2,"SELL")),
                      ("different-quantity",("beta",SECOND,1,"BUY"))]:
        check(name,order(a,*args)[0]==409 and state(a[1])==before)
    check("lost-response-replay",order(a,"beta",SECOND,2)[1]["id"]==sec[1]["id"] and state(a[1])==before)
    for tag,code,qty,side in [("oversell",SECOND,3,"SELL"),("unsupported","700004",1,"BUY"),("unknown","999999",1,"BUY")]:
        check(tag,order(a,tag,code,qty,side)[0] in (400,422) and before==state(a[1]))
    check("foreign-account",order((b[0],a[1]),"foreign",SECOND)[0]==404 and state(a[1])==before)
    configure(a[0],**{"000660.state":"DISCONNECTED"})
    check("partial-valuation-unknown",single.account(a[0])["totalAssets"] is None and
          single.account(a[0])["totals"]["stockValue"] is None)
    check("replay-after-disconnect",order(a,"alpha",PRIMARY,2)[1]["id"]==first[1]["id"] and order(a,"beta",SECOND,2)[1]["id"]==sec[1]["id"])
    check("disconnected-no-fill",order(a,"off",SECOND)[0]==422 and before==state(a[1]))
    sql("UPDATE stock_catalog SET active=FALSE WHERE code='000660'")
    try:
        check("inactive-symbol-new-order",order(a,"inactive",SECOND)[0]==422 and before==state(a[1]))
        check("inactive-symbol-confirmed-replay",order(a,"beta",SECOND,2)[1]["id"]==sec[1]["id"])
    finally:
        sql("UPDATE stock_catalog SET active=TRUE WHERE code='000660'")
    configure(a[0])
    configure(a[0],**{"000660.state":"STALE"})
    deadline=time.monotonic()+24
    while time.monotonic()<deadline:
        q=single.api("GET","service/market?symbol="+SECOND)[1]
        if q["buy"]["candidate"]["reason"]=="STALE":
            break
        time.sleep(.3)
    check("expired-second-quote",q["buy"]["candidate"]["reason"]=="STALE" and order(a,"stale",SECOND)[0]==422 and before==state(a[1]))
    configure(a[0],**{"000660.size":1})
    check("insufficient-second-depth",order(a,"more-depth",SECOND,2)[0]==422 and before==state(a[1]))
    configure(a[0])
    rejected=wait_locked(a[1],(lambda:order(a,"lock-state",SECOND),lambda:configure(a[0],**{"000660.epoch":"new","000660.state":"GENERATION"})))
    check("changed-permission-during-lock",rejected[0]==422 and before==state(a[1]))
    configure(a[0],**{"000660.ask":1002,"000660.bid":999})
    sql("CREATE TRIGGER multi_fault BEFORE INSERT ON paper_fills FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'")
    try:
        check("atomic-rollback",order(a,"db-fail",SECOND)[0]>=500 and before==state(a[1]))
    finally:
        sql("DROP TRIGGER multi_fault")
    configure(a[0],**{"000660.ask":1006,"000660.bid":1004})
    check("full-liquidation",order(a,"full",SECOND,2,"SELL")[1]["disposedCost"]=="2003" and reconcile(a[1])[1][SECOND]==(0,0,8))
    configure(b[0],ask=35000000,**{"000660.ask":35000000})
    both=single.together([lambda:order(b,"x",PRIMARY),lambda:order(b,"y",SECOND)])
    check("cross-symbol-oversubscription",sum(status==200 for status,_ in both)==1 and reconcile(b[1])[0]==15000000)
    configure(a[0])
    mixed=single.together([lambda:order(a,"mixed-sell",PRIMARY,1,"SELL"),lambda:order(a,"mixed-buy",SECOND)])
    check("different-symbol-buy-sell",all(status==200 for status,_ in mixed) and len(reconcile(a[1])[1])==2)
    same=single.together([lambda:order(a,"repeated",SECOND) for _ in range(8)])
    check("concurrent-key",all(status==200 for status,_ in same) and len({f["id"] for _,f in same})==1)
    configure(a[0],policy="QUOTE_SIMULATION")
    check("second-symbol-quote-policy",order(a,"quote-policy",SECOND)[0]==200)
    configure(a[0],policy="QUOTE_SIMULATION",**{"000660.state":"VI"})
    check("second-symbol-vi-veto",order(a,"vi",SECOND)[0]==422)
    configure(a[0])
    bench={"sameAccount":performance([actor()]),"differentAccounts":performance([actor() for _ in range(8)])}
    check("performance-ledgers",all(v["success"]==v["requests"] and v["serverCounterDelta"]["Innodb_deadlocks"]==0 for v in bench.values()))
    bench["positionPlan"]=sql(f"EXPLAIN SELECT * FROM paper_positions WHERE account_id='{a[1]}' AND symbol='000660'")
    bench["resources"]=subprocess.check_output(["docker","stats","--no-stream","--format","{{.Name}} {{.CPUPerc}} {{.MemUsage}}",
                                                 project+"-backend-1",container]).decode().splitlines()
    (out/"multi-perf.json").write_text(json.dumps(bench,indent=2))
    before=state(a[1])
    subprocess.run(["docker","restart",project+"-backend-1"],capture_output=True,check=True)
    for _ in range(100):
        if inspect("backend")["State"]["Health"]["Status"]=="healthy":
            break
        time.sleep(1)
    check("restart-positions-and-fills",before==state(a[1]) and order(a,"beta",SECOND,2)[1]["id"]==sec[1]["id"])
    check("independent-reconciliation",reconcile(a[1])[0]==int(single.account(a[0])["cash"]))
    print("MySQL multi-symbol checks",len(results),"PASS")

if __name__=="__main__":
    run()
