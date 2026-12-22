"""End-to-end synthetic HTTP authentication and real WS framing, using an internal-only test image."""
import concurrent.futures as futures
import json
import subprocess
import time

import paper_ci as ci
import paper_multisymbol_smoke as old
from paper_smoke import api, account

def run():
    ci.endpoint()
    backend=ci.inspect("backend")
    assert any("catalog-wire-fixture" in value for value in backend["Config"]["Entrypoint"])
    assert not any("/run/secrets" in m["Destination"] for m in backend["Mounts"])
    assert all(json.loads(subprocess.check_output(["docker","network","inspect",n]))[0]["Internal"]
               for n in ci.inspect("backend")["NetworkSettings"]["Networks"])
    assert api("GET","service")[1]=={"mode":"PAPER","source":"SYNTHETIC"}
    out={}
    def check(name,ok):
        out[name]=bool(ok)
        (ci.out/"wire-finance.json").write_text(json.dumps(out,indent=2))
        assert ok,name
    def control(path):
        result=subprocess.run(["docker","exec",ci.project+"-backend-1","curl","--silent","--fail",
                               "-X","POST","http://127.0.0.1:19044/fixture/"+path],capture_output=True)
        assert result.returncode==0
    def count():
        return json.loads(subprocess.check_output(["docker","exec",ci.project+"-backend-1","curl","--silent","--fail","http://127.0.0.1:19044/fixture/counts"]))
    def current(symbol):
        return api("GET","service/market?symbol="+symbol)[1]["buy"]
    for _ in range(90):
        resp=api("GET","service/market?symbol=000660")
        if resp[0]==200 and resp[1]["buy"]["available"]:break
        time.sleep(.4)
    if not resp[1]["buy"]["available"]:raise RuntimeError("wire fixture decision: "+resp[1]["buy"]["decision"]+'/'+resp[1]["buy"]["candidate"]["reason"])
    symbols=["005930","000660"]
    q=[current(s)["candidate"] for s in symbols]
    check("server-owned-without-browser",q[0]["generation"]==q[1]["generation"] and q[0]["price"]!=q[1]["price"])
    count0=count()
    check("one-connection-four-channel-registrations",count0.get("socketOpen")==1 and count0.get("subscribe")==4)
    actor=old.actor()
    first=old.order(actor,"one",symbols[0],2);second=old.order(actor,"two",symbols[1],3)
    check("raw-ws-two-independent-prices",first[0]==second[0]==200 and [int(r[1]["price"]) for r in (first,second)]==[x["price"] for x in q])
    check("opposite-symbol-key-conflict",old.order(actor,"one",symbols[1],2)[0]==409)
    before=old.state(actor[1])
    code=symbols[1]; require=lambda:control("deny?FID_INPUT_ISCD="+code)
    status=old.wait_locked(actor[1],(lambda:old.order(actor,"locked",code),require))[0]
    check("post-account-lock-policy-change",status==422 and old.state(actor[1])==before)
    check("unpriced-position-total-unknown",account(actor[0])["totalAssets"] is None)
    check("other-symbol-unaffected",current(symbols[0])["available"] and not current(code)["available"])
    control("allow?FID_INPUT_ISCD="+code)
    with futures.ThreadPoolExecutor(6) as workers:
        seen=list(workers.map(lambda i:old.order(actor,"parallel-"+str(i),symbols[i%2])[0],range(12)))
    check("cross-symbol-cash-reconciliation",seen==[200]*12 and old.reconcile(actor[1])[0]==int(account(actor[0])["cash"]))
    check("partial-sale",old.order(actor,"partial",code,1,"SELL")[0]==200)
    _,positions=old.reconcile(actor[1])
    check("full-sale-zero-cost",old.order(actor,"full",code,positions[code][0],"SELL")[0]==200 and old.reconcile(actor[1])[1][code][:2]==(0,0))
    count1=count()
    check("no-rest-inside-trades",all(count0.get(k)==count1.get(k) for k in ("tokenP","Approval","inquire-price","inquire-asking-price-exp-ccn","subscribe")))
    control("disconnect")
    # The reviewed new epoch alone cannot clear the existing veto after a disconnect.
    for _ in range(60):
        if not current(symbols[0])["available"]:break
        time.sleep(.1)
    check("disconnect-denied",old.order(actor,"disconnected",symbols[0])[0]==422)
    check("lost-response-recovered-during-cutoff",old.order(actor,"one",symbols[0],2)[1]["id"]==first[1]["id"])
    for _ in range(70):
        if count().get("socketOpen",0)>=2:break
        time.sleep(.2)
    check("new-generation-needs-release",count().get("socketOpen")==2 and not current(code)["available"])
    print("synthetic HTTP/WS and MySQL checks",len(out))


if __name__=="__main__":
    run()
