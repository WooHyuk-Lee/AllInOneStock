"""One-way, offline transfer of verified control state. No account balance or fills are copied."""
import datetime as dt
import hashlib
import json
import os
import re
import uuid

PROJECT = "aio-paper-final-06c"
SYMBOLS = ("000660", "005930")
KINDS = {"TOKEN", "APPROVAL", "REST", "CONNECT", "REGISTER"}
SEAL = "final-transfer.sealed"


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def digest(text):
    return hashlib.sha256(text.encode("ascii")).hexdigest()


def checkpoint(rows, budgets, previous, day):
    """Validate the complete sealed export against the predecessor's two host witnesses."""
    heads = {}
    for symbol in SYMBOLS:
        chain = rows[symbol]
        require(chain, "Missing restriction history")
        parent = "GENESIS"
        for i, (revision, mask, generation, observed, evidence, value) in enumerate(chain, 1):
            require(type(revision) is int and revision == i and type(mask) is int and 0 <= mask <= 15
                    and re.fullmatch(r"[A-Za-z0-9_-]{1,64}", generation)
                    and all(type(n) is int and 0 <= n < 2**63 for n in (observed, evidence)), "Invalid restriction event")
            parent = digest("|".join(map(str, ("REAL", symbol, parent, revision, mask, generation, observed, evidence))))
            require(value == parent, "Restriction chain mismatch")
        require(parent == previous[symbol], "Frozen restriction witness differs")
        heads[symbol] = parent
    require(set(rows) == set(SYMBOLS), "Unexpected scope")
    seen = set()
    for date, op, cap, used, last in budgets:
        require(dt.date.fromisoformat(date).isoformat() == date and op in KINDS and (date, op) not in seen
                and all(type(n) is int for n in (cap, used, last)) and 0 <= used <= cap < 2**31
                and 0 <= last < 2**63 and (not used or last > 0), "Invalid provider history")
        seen.add((date, op))
    require({op for date, op in seen if date == day} == KINDS, "Current provider day is unreconciled")
    return heads, digest("".join("|".join(map(str, row))+"\n" for row in sorted(budgets)))


def read_checked(path, object_id):
    identity = object_id(path, False)
    data = path.read_bytes()
    require(identity == object_id(path, False), "Host object changed")
    return data


def create(path, text):
    with path.open("x", encoding="ascii", newline="\n") as out:
        out.write(text)
        out.flush()
        os.fsync(out.fileno())


def check_previous_permits(operator, object_id):
    # Both historical issuer layouts are fixed. Inspect directories directly so
    # an inaccessible directory cannot silently look like an empty one.
    directories=[operator/"session"]
    sessions=operator/"sessions"
    if os.path.lexists(sessions):
        object_id(sessions,True)
        directories.extend(sessions.iterdir())
    for directory in directories:
        object_id(directory,True)
        approval=directory/"approval.json"
        if os.path.lexists(approval):
            doc=json.loads(read_checked(approval,object_id))
            grant=doc.get("grant",doc)
            sid=str(uuid.UUID(grant.get("session",grant)["id"]))
            for marker in ("paper-"+sid+".used","stop-"+sid):
                object_id(operator/"ledger"/marker,False)


def initial_control_state(old, ledger, identity, day, seal, state, object_id, legacy_facts, now_ms, session_end, limits):
    """A prospective opening entry, independently reviewed against a frozen pre-V10 installation."""
    require(legacy_facts is not None and now_ms is not None, "Missing pre-V10 evidence")
    # A surviving V10 witness, even an unfinished one, rules out first operation.
    require(not any(p.name.startswith(("restrictions-", "final-budget", "final-binding", "final-origin",
                                       "final-registration")) for p in old.iterdir()), "Existing V10 ledger evidence")
    raw = read_checked(ledger.parent / "reviewed-initial-baseline.json", object_id)
    require(hashlib.sha256(raw).hexdigest() == seal["initialReviewSha256"], "Opening review changed")
    review = json.loads(raw)
    facts = legacy_facts()
    require(review["source"] == facts and facts["schema"] == "PRE_V10" and facts["sourceDb"] == state["sourceDb"]
            and review["target"] == identity and review["day"] == day
            and review["priorMarketState"] == "UNKNOWN" and review["observationScope"].strip()
            and review["historyConclusion"] == "NO_V10_DEPLOYMENT_OR_USE"
            and str(uuid.UUID(review["operationId"])) == review["operationId"], "Unverified operational origin")
    started = review["startedAt"]
    require(type(started) is int and type(session_end) is int and 0 < started <= now_ms <= session_end <= review["validUntil"]
            and now_ms < review["validUntil"]
            and all(dt.datetime.fromtimestamp(t/1000, dt.timezone(dt.timedelta(hours=9))).date().isoformat() == day
                    for t in (started,now_ms,review["validUntil"])), "Opening review expired or outside its day")
    account = review["accountReview"]
    usage_raw = read_checked(ledger.parent / "reviewed-provider-usage.json", object_id)
    require(account["exclusiveUseConfirmed"] is True and account["limitsAndRemainingConfirmed"] is True
            and account["issuanceCooldownConfirmed"] is True and account["externalUsageReconciled"] is True
            and account["providerKeyHash"] == identity["providerKeyHash"] and account["day"] == day
            and re.fullmatch(r"[0-9a-f]{64}",account["evidenceSha256"])
            and hashlib.sha256(usage_raw).hexdigest() == account["evidenceSha256"], "Provider account review incomplete")
    usage = json.loads(usage_raw)
    require(usage["providerKeyHash"] == identity["providerKeyHash"] and usage["day"] == day
            and usage["budgets"] == state["budgets"] and usage["sourceReference"].strip()
            and usage["officialLimitReference"].strip() and limits is not None
            and type(usage["minimumSpacingMillis"]) is int and 0 < usage["minimumSpacingMillis"] <= limits["spacingMillis"]
            and type(usage["minimumAuthCooldownMillis"]) is int and 0 < usage["minimumAuthCooldownMillis"] <= limits["authCooldownMillis"]
            and {op:cap for d,op,cap,used,last in usage["budgets"] if d==day} == limits["dailyCaps"]
            and type(usage["checkedAt"]) is int and 0 < usage["checkedAt"] <= started
            and dt.datetime.fromtimestamp(usage["checkedAt"]/1000,dt.timezone(dt.timedelta(hours=9))).date().isoformat()==day,
            "Account-wide usage or date differs")
    require(state["events"] == {} and set(review["knownRestrictions"]) == set(SYMBOLS),
            "Historical events cannot be supplied for first operation")
    events, heads = {}, {}
    for symbol in SYMBOLS:
        entry = review["knownRestrictions"][symbol]
        mask, evidence = entry["mask"], entry["evidenceAt"]
        require(type(mask) is int and 0 <= mask <= 15 and type(evidence) is int and 0 <= evidence <= started
                and (not mask or evidence > 0) and entry["reference"].strip(), "Invalid known restriction")
        floor = facts["historicalMaskFloor"][symbol]
        require((mask & floor) == floor, "Reviewed mask drops a known restriction")
        # This row marks the beginning of the new ledger. A zero mask denotes
        # no carried veto, never a historical observation of an open market.
        generation = "BASELINE_" + uuid.UUID(review["operationId"]).hex
        h = digest(f"REAL|{symbol}|GENESIS|1|{mask}|{generation}|{started}|{evidence}")
        events[symbol] = [[1,mask,generation,started,evidence,h]]
        heads[symbol] = h
    result = checkpoint(events,state["budgets"],heads,day)
    balances = {(date,op):(used,last) for date,op,cap,used,last in state["budgets"]}
    for date,op,min_used,last_bound in facts["usageFloor"]:
        used,last = balances.get((date,op),(-1,-1))
        require(used >= min_used and last >= last_bound, "Provider opening balance erases observed use or cooldown")
    for (date,op),(used,last) in balances.items():
        require(date <= day and last <= started and (not last or
                dt.datetime.fromtimestamp(last/1000,dt.timezone(dt.timedelta(hours=9))).date().isoformat()==date),
                "Invalid provider accounting date")
    return events, result


def registration(old, ledger, identity, day, sql, object_id, first, source_sql, *, legacy_facts=None, now_ms=None,
                 session_end=None, limits=None):
    """A separately reviewed seal in the *old* fixed host ledger is the trust anchor.

    It names the target filesystem objects, released binaries, DB and provider key,
    and pins the frozen V10 export reconciled with other users of the credential.
    Never derive this seal from an empty target or create it during issuance.
    """
    require(object_id(old, True) != object_id(ledger, True), "Overlapping operator ledgers")
    require(identity["hostLedger"]==list(object_id(ledger,True)) and identity["operator"]==list(object_id(ledger.parent,True)),
            "Operator filesystem identity differs")
    seal_bytes=read_checked(old / SEAL, object_id)
    seal = json.loads(seal_bytes)
    # Independent review is outside both ledger directories. Replacing either
    # directory (even with a byte-for-byte copy) must invalidate the handoff.
    seal_hash = hashlib.sha256(seal_bytes).hexdigest()
    reviewed=json.loads(read_checked(ledger.parent/"reviewed-final-handoff.json",object_id))
    require(reviewed=={"sourceLedger":list(object_id(old,True)), "targetLedger":list(object_id(ledger,True)),
                       "sealSha256":seal_hash}, "Independently reviewed handoff differs")
    export = read_checked(old / "final-control-export.json", object_id)
    require(type(seal["format"]) is int and seal["format"] in (1,2) and seal["target"] == identity and identity["project"] == PROJECT
            and seal["exportSha256"] == hashlib.sha256(export).hexdigest()
            and seal["sourceDb"] == read_checked(old / "mysql.uuid", object_id).decode().strip()
            and seal["sourceDb"] != identity["mysqlUuid"] and seal["reviewedDay"] == day,
            "Unverified one-way handoff")
    account = str(uuid.UUID(identity["account"]))
    require(account == identity["account"] and sql("SELECT @@server_uuid") == identity["mysqlUuid"]
            and sql(f"SELECT COUNT(*) FROM paper_accounts WHERE account_id='{account}'") == "1",
            "Destination database or account changed")
    state = json.loads(export)
    require(state["sourceDb"] == seal["sourceDb"] and state["providerKeyHash"] == identity["providerKeyHash"]
            and state["externalUsageReconciled"] is True and state["observationGaps"] == "UNKNOWN",
            "Incomplete source or account-wide budget")
    if seal["format"] == 2:
        events, (heads,budget_hash) = initial_control_state(old,ledger,identity,day,seal,state,object_id,
                                                           legacy_facts,now_ms,session_end,limits)
    else:
        events = state["events"]
        heads,budget_hash = transfer_state(old,state,day,seal,object_id,source_sql)
    claim = old/"final-transfer.used"
    require(read_checked(old/SEAL, object_id)==seal_bytes, "Handoff changed during inspection")
    binding = {k: identity[k] for k in ("project", "mysqlUuid", "account", "image", "jarSha256")}
    if not first:
        require(read_checked(claim, object_id).decode() == seal_hash
                and json.loads(read_checked(ledger/"final-binding.json", object_id)) == binding
                and read_checked(ledger/"final-origin.sha256", object_id).decode() == seal["exportSha256"]
                and not os.path.lexists(ledger/"final-registration.pending"), "Registration incomplete or changed")
        for symbol in SYMBOLS:
            rev, *_, h = events[symbol][-1]
            require(sql(f"SELECT digest FROM paper_restriction_events WHERE environment='REAL' AND symbol='{symbol}' AND revision={rev}") == h
                    and sql(f"SELECT COUNT(*) FROM paper_quote_sessions WHERE environment='REAL' AND symbol='{symbol}' AND claimed=TRUE") == "1",
                    "Imported control history lost")
        return
    require(not os.path.lexists(claim) and not any(ledger.iterdir()), "Destination or transfer already used")
    for table in ("paper_positions", "paper_fills", "paper_provider_budget", "paper_restriction_events"):
        require(sql("SELECT COUNT(*) FROM "+table) == "0", "Destination is not a fresh ledger")
    require(sql("SELECT COUNT(*) FROM paper_quote_sessions WHERE claimed=TRUE") == "0"
            and sql("SELECT COUNT(*) FROM paper_accounts") == "1", "Unexpected pre-existing claims or accounts")
    pending = ledger/"final-registration.pending"
    create(claim, seal_hash)
    create(pending, seal["exportSha256"])
    statements = ["START TRANSACTION"]
    for symbol in SYMBOLS:
        for rev, mask, gen, obs, ev, h in events[symbol]:
            statements.append(f"INSERT INTO paper_restriction_events VALUES('REAL','{symbol}',{rev},{mask},'{gen}',{obs},{ev},'{h}')")
        statements.append(f"INSERT INTO paper_quote_sessions VALUES('REAL','{symbol}',TRUE) ON DUPLICATE KEY UPDATE claimed=TRUE")
    for date, op, cap, used, last in state["budgets"]:
        statements.append(f"INSERT INTO paper_provider_budget VALUES('{date}','{op}',{cap},{used},{last})")
    sql(";".join([*statements, "COMMIT"]))
    for symbol, head in heads.items():
        create(ledger/f"restrictions-REAL-{symbol}.sha256", head)
    create(ledger/"mysql.uuid", identity["mysqlUuid"]+"\n")
    create(ledger/"volumes.json", json.dumps(identity["volumes"], sort_keys=True))
    create(ledger/"final-budget.sha256", budget_hash)
    create(ledger/"final-origin.sha256", seal["exportSha256"])
    create(ledger/"final-binding.json", json.dumps(binding, sort_keys=True))
    pending.unlink()


def transfer_state(old,state,day,seal,object_id,source_sql):
    previous = {}
    for symbol in SYMBOLS:
        witness = old / ("restrictions-REAL-" + symbol + ".sha256")
        require(all(not os.path.lexists(str(witness)+suffix) for suffix in (".open", ".pending")),
                "Unclosed predecessor restriction journal")
        previous[symbol] = read_checked(witness, object_id).decode()
    heads, budget_hash = checkpoint(state["events"], state["budgets"], previous, day)
    require(source_sql("SELECT @@server_uuid")==seal["sourceDb"], "Frozen source database differs")
    for symbol in SYMBOLS:
        rows=source_sql("SELECT revision,restriction_mask,generation,observed_at,evidence_at,digest "
                        f"FROM paper_restriction_events WHERE environment='REAL' AND symbol='{symbol}' ORDER BY revision")
        require(rows.splitlines()==["\t".join(map(str,r)) for r in state["events"][symbol]],
                "Frozen source chain differs from sealed history")
    prior_rows=source_sql("SELECT trade_day,operation,approved_limit,used_count,last_attempt FROM paper_provider_budget ORDER BY trade_day,operation")
    reconciled={(date,kind):(cap,used,last) for date,kind,cap,used,last in state["budgets"]}
    current=set()
    for row in prior_rows.splitlines():
        date,kind,cap,used,last=row.split("\t")
        if date==day:
            current.add(kind)
        target=reconciled.get((date,kind))
        require(target is not None and target[0]==int(cap) and target[1]>=int(used) and target[2]>=int(last),
                "Reconciled account budget would erase prior usage")
    require(current==KINDS,"Predecessor has no complete reviewed provider day")
    return heads,budget_hash
