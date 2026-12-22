"""Host-side continuity for a bounded PAPER attempt. No broker transport or credential access."""
import datetime as dt
import json
import os
from pathlib import Path
import sys
import time
import uuid

from paper_gate_b_permit import KST, fill_fingerprint, object_id, write_new


def encode(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False)


class RecoveryDenied(ValueError):
    """Messages are local policy reasons, never provider responses."""


def ensure(ok, message):
    if not ok:
        raise RecoveryDenied(message)


def atomic_record(path, value):
    tmp = path.with_suffix(".writing")
    tmp.write_text(encode(value), encoding="utf8")
    deadline = time.monotonic() + 0.5
    while True:
        try:
            tmp.replace(path)
            return
        except PermissionError as exc:
            if os.name != "nt" or getattr(exc, "winerror", None) not in (5, 32, 33) or time.monotonic() >= deadline:
                raise
            time.sleep(.025)


def new_attempt(operator, prior, account, database, original, review):
    """Fix the original fill before exposing a new session path to Compose."""
    sid = str(uuid.uuid4())
    prior, account, database = (str(uuid.UUID(v)) for v in (prior, account, database))
    ensure(original["s"]=="005930" and original["dir"]=="BUY" and original["qty"]==1
           and original["gen"] and original["k"], "Missing original Samsung buy")
    object_id(operator, True)
    for name in ("paper-"+prior+".used", "stop-"+prior, "mysql.uuid", "volumes.json"):
        object_id(operator/"ledger"/name, False)
    ensure((operator/"ledger/mysql.uuid").read_text().strip()==database, "Wrong database anchor")
    object_id(operator/"session/approval.json", False)
    old = json.loads((operator/"session/approval.json").read_bytes())["session"]
    ensure((old["id"],old["account"],old["mysqlUuid"])==(prior,account,database), "Wrong previous grant")
    for parent in ("attempts","sessions"):
        (operator/parent).mkdir(exist_ok=True)
        object_id(operator/parent, True)
    evidence = operator/"attempts"/sid
    evidence.mkdir()
    mount = operator/"sessions"/sid
    mount.mkdir()
    write_new(mount/"review.json", encode(review))
    binding = dict(session=sid,previous=prior,account=account,db=database,
                   initialFill=fill_fingerprint(original),previousGeneration=original["gen"])
    write_new(evidence/"baseline.json", encode(binding))
    return evidence, mount


def reconcile_resume(binding, state, epoch, day):
    """Amounts are checked in memory; neither prices nor order keys go to evidence."""
    rows = state["fills"]
    ensure(1 <= len(rows) <= 4 and fill_fingerprint(rows[0]) == binding["initialFill"], "Original fill changed")
    ensure((epoch is None and len(rows)==1) or (epoch and epoch != binding["previousGeneration"]), "Old or absent generation")
    cash = 50_000_000
    positions = {}
    keys = set()
    directions = set()
    last_id = 0
    for index, row in enumerate(rows):
        symbol, side, price = row["s"], row["dir"], row["price"]
        ensure(symbol in ("005930","000660") and side in ("BUY","SELL") and (symbol,side) not in directions,
               "Unexpected or repeated direction")
        ensure(row["id"] > last_id and row["k"] and row["k"] not in keys, "Duplicate fill or order key")
        ensure(row["qty"] == 1 and price == row["gross"] and price > 0 and row["size"] >= 1 and row["fee"] == 0
               and (row["source"],row["env"],row["policy"]) == ("KIS","REAL","QUOTE_SIMULATION"), "Fill contract")
        if index:
            ensure(row["gen"] == epoch and row["v"] > 0 and 0 <= row["d"]-row["r"] <= 20000
                   and -2000 <= row["d"]-row["t"] <= 20000
                   and dt.datetime.fromtimestamp(row["t"]/1000,KST).date().isoformat()==day, "New fill time or generation")
        n,cost,realized = positions.get(symbol,[0,0,0])
        if side == "BUY":
            ensure(n == 0 and row["disposed"] == row["delta"] == 0, "Buy cost")
            n,cost = 1,price
            cash -= price
        else:
            ensure(n == 1 and row["disposed"] == cost and row["delta"] == price-cost, "Sell cost")
            realized += price-cost
            n,cost = 0,0
            cash += price
        ensure(cash >= 0, "Negative cash")
        positions[symbol] = [n,cost,realized]
        last_id = row["id"]
        keys.add(row["k"])
        directions.add((symbol,side))
    ensure(state["cash"]==cash and state["positions"]==positions and positions["005930"]==
           [state[k] for k in ("originalShares","originalCost","originalRealized")], "Ledger mismatch")
    return rows[1:]


def check_counts(attempts):
    caps = {"TOKEN":1,"APPROVAL":1,"PRICE":2,"BOOK":2}
    ensure(isinstance(attempts,dict) and all(k in caps and type(n) is int and 0 <= n <= caps[k]
           for k,n in attempts.items()), "Provider budget exceeded or unknown")


def supervise(evidence, binding, sample, revoke, shutdown_receipt, restore_off, seconds=600, *, start=None, clock=time.monotonic):
    """Single use. Callback I/O must be deadline-bounded. Broker expiry remains independent."""
    ensure(evidence.name == binding["session"] and json.loads((evidence/"baseline.json").read_bytes()) == binding,
           "Attempt binding changed")
    ensure(0 < seconds <= 600, "Invalid duration")
    deadline = clock() + seconds
    write_new(evidence/"single-start", encode({"seconds":seconds}))
    reason = "TIME_LIMIT"
    previous = {}
    terminal = None
    accounting = "UNVERIFIED"
    off = revoked = False
    try:
        ensure(not any((evidence/name).exists() for name in ("off.json","ready.json","progress.json","ended.json")),
               "Unexpected previous attempt evidence")
        if start is not None:
            start()
        while clock() < deadline:
            state = sample(deadline)
            counts = state["calls"]
            check_counts(counts)
            ensure(all(counts.get(k,0)>=n for k,n in previous.items()), "Counter regression")
            previous = counts.copy()
            ensure(type(state["connectionAttempts"]) is int and 0 <= state["connectionAttempts"] <= 1
                   and type(state["orderAttempts"]) is int and state["orderAttempts"] == 0, "Transport scope")
            if clock() >= deadline:
                break
            if state.get("ready") and not (evidence/"ready.json").exists():
                write_new(evidence/"ready.json",encode({"ready":True}))
            atomic_record(evidence/"progress.json", state)
            if state.get("finished"):
                reason = "REVIEW_COMPLETE"
                break
    except Exception as exc:
        reason = str(exc) if isinstance(exc,RecoveryDenied) else type(exc).__name__
    finally:
        try:
            revoke()
            revoked = True
            receipt = shutdown_receipt()
            if isinstance(receipt,dict) and isinstance(receipt.get("calls"),dict):
                counts = receipt["calls"]
                ensure(all(type(n) is int and n>=0 and k in {"TOKEN","APPROVAL","PRICE","BOOK"}
                           for k,n in counts.items()), "Unknown final counters")
                ensure(all(counts.get(k,0)>=n for k,n in previous.items()), "Final counter regression")
                terminal = counts
                try:
                    check_counts(terminal)
                    accounting = "VERIFIED"
                except RecoveryDenied:
                    accounting = "EXCEEDED"
                    reason = "Final provider budget exceeded"
        except Exception as exc:
            terminal = None
            reason = "SHUTDOWN_"+type(exc).__name__
        finally:
            # This callback must stop the live process even if writing its stop marker failed.
            try:
                off = restore_off() is True
            except Exception as exc:
                reason = "OFF_"+type(exc).__name__
        result = dict(reason=reason,revoked=revoked,offVerified=off,finalCalls=terminal,
                      accounting=accounting,lastObserved=previous)
        try:
            if off:
                write_new(evidence/"off.json", encode({"off":True}))
            write_new(evidence/"ended.json", encode(result))
        except OSError:
            result["evidenceWriteFailed"] = True
            print("Terminal evidence write failed. OFF verification:",off,"accounting:",result["accounting"],file=sys.stderr)
    return result
