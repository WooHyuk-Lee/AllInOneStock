"""Stopped-environment, same-day budget amendments. Values are local ceilings, not provider entitlements."""
import contextlib
import datetime as dt
import hashlib
import json
import os
import re
import uuid
from pathlib import Path

from paper_final_registration import KINDS, create, read_checked, require

SELECT_ROWS = ("SELECT trade_day,operation,approved_limit,used_count,last_attempt FROM paper_provider_budget "
               "ORDER BY trade_day,operation")
KST=dt.timezone(dt.timedelta(hours=9))


def canonical(obj):
    return json.dumps(obj,sort_keys=True,separators=(",",":")).encode("ascii")


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def profile_caps(profile):
    require(profile in ("FINAL_LIVE_A","FINAL_LIVE_B"),"Unknown final profile")
    connects=2 if profile=="FINAL_LIVE_A" else 1
    return dict(TOKEN=1,APPROVAL=1,REST=4,CONNECT=connects,REGISTER=6*connects)


@contextlib.contextmanager
def operator_lock(root, object_id):
    path=root/"final-issuer.lock"
    if not path.exists():
        try:create(path,"1")
        except FileExistsError:pass
    object_id(path,False)
    with path.open("r+b") as f:
        if os.name=="nt":
            import msvcrt
            msvcrt.locking(f.fileno(),msvcrt.LK_NBLCK,1)
        else:
            import fcntl
            fcntl.flock(f,fcntl.LOCK_EX|fcntl.LOCK_NB)
        yield


def rows_from(text):
    rows=[]
    for line in text.splitlines():
        d,k,c,u,t=line.split("\t")
        require(dt.date.fromisoformat(d).isoformat()==d and k in KINDS,"Unknown budget row")
        row=[d,k,int(c),int(u),int(t)]
        require(0<=row[3]<=row[2]<2**31 and 0<=row[4]<2**63 and (not row[3] or row[4]>0),"Invalid budget values")
        rows.append(row)
    require(rows==sorted(rows) and len({(r[0],r[1]) for r in rows})==len(rows),"Duplicate/unordered budget rows")
    return rows


def witness(rows):
    return digest("".join("|".join(map(str,r))+"\n" for r in rows).encode("ascii"))


def day_caps(rows,day):
    caps={k:c for d,k,c,u,t in rows if d==day}
    require(set(caps)==KINDS,"Missing reviewed day")
    return caps


def policy(limits):
    return dict(caps=limits["dailyCaps"],spacingMillis=limits["spacingMillis"],authCooldownMillis=limits["authCooldownMillis"])


def checked_plan(review, seal, identity, day, rows, old, new, now, sid):
    require(review["format"]==1 and review["seal"]==seal and review["identity"]==digest(canonical(identity))
            and review["day"]==day and review["session"]==sid and str(uuid.UUID(sid))==sid,"Amendment binding differs")
    require(review["beforeWitness"]==witness(rows) and review["oldPolicy"]==old and review["newPolicy"]==new,
            "Amendment checkpoint differs")
    require(set(review["newPolicy"]["caps"])==KINDS and day_caps(rows,day)==old["caps"],"Old cap mismatch")
    require(all(type(v) is int and old["caps"][k]<=v<2**31 for k,v in new["caps"].items())
            and old["caps"]!=new["caps"],"Only bounded increases are permitted")
    require(all(old[k]==new[k] for k in ("spacingMillis","authCooldownMillis")),"Spacing or cooldown changed")
    require(review["accountReconciled"] is True and review["exclusive"] is True and review["reason"].strip()
            and review["limitReference"].startswith("https://apiportal.koreainvestment.com/") and
            review["accountUsage"]=={k:[u,t] for d,k,c,u,t in rows if d==day},"Account or usage not reconciled")
    require(0<review["checkedAt"]<=now<review["expiresAt"] and all(dt.datetime.fromtimestamp(t/1000,KST).date().isoformat()==day
            for t in (review["checkedAt"],now,review["expiresAt"])),"Expired budget review")
    return [[d,k,new["caps"][k] if d==day else c,u,t] for d,k,c,u,t in rows]


def budget_tx(rows,day,caps):
    # All rows locked; any stale/missing state aborts before UPDATE. No write to used_count or last_attempt.
    guards=["(trade_day='%s' AND operation='%s' AND approved_limit=%d AND used_count=%d AND last_attempt=%d)"%tuple(r) for r in rows]
    clauses=" ".join("WHEN '%s' THEN %d"%(k,v) for k,v in sorted(caps.items()))
    return ("CREATE TEMPORARY TABLE budget_assertion(ok TINYINT CHECK(ok=1));START TRANSACTION;"
            "SELECT trade_day,operation FROM paper_provider_budget ORDER BY trade_day,operation FOR UPDATE;"
            "INSERT INTO budget_assertion SELECT (COUNT(*)=%d AND SUM(%s)=%d) FROM paper_provider_budget;"%
            (len(rows)," OR ".join(guards),len(rows))+
            "UPDATE paper_provider_budget SET approved_limit=CASE operation "+clauses+" END WHERE trade_day='"+day+"';COMMIT")


def atomic_file(path,raw):
    temp=path.with_name(path.name+".amending")
    with temp.open("xb") as f:
        f.write(raw);f.flush();os.fsync(f.fileno())
    os.replace(temp,path)


def amendment_chain(ledger,day,seal,identity,opening,object_id):
    previous=opening; parent=seal
    files=sorted(ledger.glob("final-day-"+day+"-*.json"))
    for i,path in enumerate(files,1):
        require(path.name=="final-day-%s-%04d.json"%(day,i),"Missing budget revision")
        raw=read_checked(path,object_id);receipt=json.loads(raw);rev=receipt["review"]
        require(receipt["parent"]==parent and receipt["sequence"]==i and rev["oldPolicy"]==previous and
                rev["seal"]==seal and rev["identity"]==digest(canonical(identity)) and rev["day"]==day,
                "Budget revision chain differs")
        before=receipt["before"];after=checked_plan(rev,seal,identity,day,before,previous,rev["newPolicy"],receipt["at"],rev["session"])
        require(receipt["afterWitness"]==witness(after),"Invalid budget revision")
        previous=rev["newPolicy"];parent=digest(raw)
    return previous,parent,len(files)


def control(old,ledger,identity,day,limits,session,sql,object_id,now,apply,recheck):
    """Called only after ordinary final enrollment, image, account and container checks, under the issuer lock."""
    require(not any(os.path.lexists(ledger/x) for x in ("final-budget.pending","final-budget-review.pending")),
            "Budget revision incomplete; inspect pending evidence offline")
    seal=read_checked(old/"final-transfer.used",object_id).decode()
    raw=read_checked(ledger.parent/"reviewed-provider-usage.json",object_id)
    opening=json.loads(raw)
    initial=dict(caps=day_caps(opening["budgets"],day),spacingMillis=limits["spacingMillis"],
                 authCooldownMillis=limits["authCooldownMillis"])
    effective,parent,n=amendment_chain(ledger,day,seal,identity,initial,object_id)
    requested=policy(limits);policy_file=ledger/("budget-"+day+".json")
    rows=rows_from(sql(SELECT_ROWS))
    require(read_checked(ledger/"final-budget.sha256",object_id).decode()==witness(rows)
            and day_caps(rows,day)==effective["caps"],"Current budget witness or caps differ")
    if policy_file.exists():
        require(json.loads(read_checked(policy_file,object_id))==effective,"Current day policy differs")
    if not apply:
        require(requested==effective,"Reviewed amendment required")
        return
    require(policy_file.is_file(),"Missing original issued policy")
    review=json.loads(read_checked(session/"budget-review.json",object_id))
    after=checked_plan(review,seal,identity,day,rows,effective,requested,now,session.name)
    receipt=dict(sequence=n+1,parent=parent,review=review,before=rows,afterWitness=witness(after),at=now)
    recheck()
    pending=ledger/"final-budget-review.pending";create(pending,canonical(receipt).decode())
    # A crash leaves the issuer blocked. The original runtime also rejects the pending budget witness.
    runtime_pending=ledger/"final-budget.pending";create(runtime_pending,witness(after))
    sql(budget_tx(rows,day,requested["caps"]))
    require(rows_from(sql(SELECT_ROWS))==after,"Budget amendment readback differs")
    recheck()
    atomic_file(policy_file,canonical(requested))
    os.replace(runtime_pending,ledger/"final-budget.sha256")
    create(ledger/("final-day-%s-%04d.json"%(day,n+1)),canonical(receipt).decode())
    pending.unlink()
