"""PAPER watchlist and seek pagination on disposable, internal synthetic MySQL only."""
import concurrent.futures
import json
import subprocess
import uuid
from datetime import datetime, timedelta

from paper_ci import endpoint, inspect, out, sql
from paper_smoke import api, issue, user


def run():
    endpoint()
    networks = inspect("backend")["NetworkSettings"]["Networks"]
    assert all(json.loads(subprocess.check_output(["docker", "network", "inspect", n]))[0]["Internal"] for n in networks)
    assert api("GET", "service")[1] == {"mode": "PAPER", "source": "SYNTHETIC"}
    _, alice = user()
    _, bob = user()
    results = {}
    def check(name, ok):
        results[name] = bool(ok)
        (out/"features.json").write_text(json.dumps(results, indent=2))
        assert ok, name
    def favorites(token):
        return api("GET", "paper/watchlist", token=token)
    code = "000660"
    target = "paper/watchlist/" + code
    check("authentication", favorites(None)[0] == 401)
    check("account-independent", api("GET","paper/account",token=alice)[0] == 404 and favorites(alice)==(200,[]))
    with concurrent.futures.ThreadPoolExecutor(6) as workers:
        check("concurrent-idempotent-add", all(r==204 for r in workers.map(lambda _: api("PUT",target,token=alice)[0],range(12))))
    check("database-unique-user-symbol", [v["code"] for v in favorites(alice)[1]] == [code])
    check("isolated-users", favorites(bob)==(200,[]) and api("DELETE",target,token=bob)[0]==204 and len(favorites(alice)[1])==1)
    sql("UPDATE stock_catalog SET active=0 WHERE code='000660'")
    try:
        check("delisted-removable", not favorites(alice)[1][0]["active"] and api("PUT",target,token=bob)[0]==404)
        check("repeat-remove", all(api("DELETE",target,token=alice)[0]==204 for _ in range(2)))
    finally:
        sql("UPDATE stock_catalog SET active=1 WHERE code='000660'")
    check("unknown-rejected", api("PUT","paper/watchlist/999999",token=alice)[0]==404)
    account = str(uuid.UUID(issue(alice)))
    path = "paper/accounts/"+account+"/orders"
    keys=[]
    for i in range(46):
        symbol = ["005930","000660"][i%2]
        side = "BUY" if i<26 else "SELL"
        key = "history-"+str(i)
        status,fill=api("POST",path,dict(symbol=symbol,side=side,quantity=1),alice,key)
        assert status==200,(i,status)
        keys.append(fill["id"])
    # Force a valid tied millisecond for deterministic seek-boundary coverage in this new fixture account.
    stamp=1_800_000_000_000
    sql(f"UPDATE paper_fills SET decided_at={stamp} WHERE account_id='{account}'")
    # Asia/Seoul date without relying on a system timezone database on Windows.
    from datetime import timezone
    day=datetime.fromtimestamp(stamp/1000,timezone(timedelta(hours=9))).date()
    def search(query="",token=alice):
        return api("GET",path+"/search?"+query,token=token)
    first=search()[1]
    second=search("cursor="+first["nextCursor"])[1]
    last=search("cursor="+second["nextCursor"])[1]
    ids=[r["id"] for page in [first,second,last] for r in page["items"]]
    check("stable-tie-pagination", ids==list(reversed(keys)) and last["nextCursor"] is None)
    combined=search(f"symbol=000660&side=SELL&from={day}&to={day}")[1]["items"]
    check("full-ledger-composite",len(combined)==10 and all(r["symbol"]==code and r["side"]=="SELL" for r in combined))
    check("outside-kst-day",search("to="+str(day-timedelta(days=1)))[1]["items"]==[])
    check("filter-validation",all(search(q)[0]==400 for q in ("cursor=bad","symbol=bad","side=UNKNOWN","from=2026-12-10&to=2026-12-01")))
    check("foreign-account-rejected",search(token=bob)[0]==404)
    check("legacy-page-and-recovery",len(api("GET",path+"?page=0",token=alice)[1])==20 and
          api("GET",path+"/by-key?key=history-0",token=alice)[1]["order"]["id"]==keys[0])
    # The benchmark table lives only in this MySQL session. No persistent financial rows are added.
    explain = sql(f"""CREATE TEMPORARY TABLE search_bench LIKE paper_fills;
        SET SESSION cte_max_recursion_depth=13000;
        INSERT INTO search_bench (account_id,request_key,symbol,side,quantity,price,gross,fee,disposed_cost,realized_delta,price_source,generation,state_version,source_time,received_at,decided_at)
        WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<12000)
        SELECT CONCAT('bench-',MOD(i,4)),CAST(i AS CHAR),IF(MOD(i,3)=0,'005930','000660'),IF(MOD(i,7)=0,'SELL','BUY'),1,100,100,0,0,0,'SYNTHETIC','bench',1,1,1,{stamp}-FLOOR(i/4) FROM n;
        EXPLAIN ANALYZE SELECT * FROM search_bench WHERE account_id='bench-0' AND symbol='000660' AND side='SELL' ORDER BY decided_at DESC,fill_id DESC LIMIT 21;
        EXPLAIN ANALYZE SELECT * FROM search_bench IGNORE INDEX(ix_paper_fill_symbol_time,ix_paper_fill_time) WHERE account_id='bench-0' AND symbol='000660' AND side='SELL' ORDER BY decided_at DESC,fill_id DESC LIMIT 21;""")
    (out/"fill-search-plans.txt").write_text(explain)
    check("indexed-12000-row-plan","ix_paper_fill_symbol_time" in explain and "actual time" in explain)
    print("PAPER watchlist/history checks",len(results))
if __name__=="__main__":
    run()
