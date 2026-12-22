"""Local operator only. Verify a stopped Gate B container before writing its one-use permit.
Does not start Docker services, open a KIS connection, modify credentials or trade.
"""
import argparse
import datetime as dt
import hashlib
import json
import io
import os
import re
import stat
import sys
import tarfile
import tempfile
from pathlib import Path
import subprocess
import uuid
import zipfile
import paper_final_registration as final
import paper_final_budget as budgets

ROOT = Path(__file__).resolve().parents[1]
OP = ROOT / "docs/paper-b/live-gate-b/operator"
PROJECT = "aio-paper-gate-b"
MULTI_PROJECT = "aio-paper-multi-gate"
MULTI_OPERATOR = ROOT / "docs/paper-b/multi-live-gate/operator"
KST = dt.timezone(dt.timedelta(hours=9))

def require(condition, reason):
    if not condition:
        raise SystemExit(reason)

def docker(*args):
    result = subprocess.run(["docker", *args], capture_output=True)
    require(result.returncode == 0, "Docker inspection failed")
    return result.stdout

def inspect(service):
    info, = json.loads(docker("inspect", PROJECT+"-"+service+"-1"))
    labels = info["Config"]["Labels"]
    require(labels.get("com.docker.compose.project") == PROJECT and labels.get("com.docker.compose.service") == service,
            "Unexpected Compose identity")
    return info

def local_engine():
    require(not any(os.environ.get(k) for k in ("DOCKER_HOST", "DOCKER_TLS_VERIFY", "DOCKER_CERT_PATH")),
            "Unverified Docker endpoint override")
    context = docker("context", "show").decode().strip()
    endpoint = docker("context", "inspect", context, "--format", "{{.Endpoints.docker.Host}}").decode().strip()
    if os.name == "nt":
        require(context == "desktop-linux" and endpoint == "npipe:////./pipe/dockerDesktopLinuxEngine", "Expected local Docker Desktop Linux engine")
    else:
        require(sys.platform == "linux" and context == "default" and endpoint == "unix:///var/run/docker.sock"
                and stat.S_ISSOCK(os.stat("/var/run/docker.sock").st_mode)
                and not Path("/.dockerenv").exists(),
                "Expected local Linux Docker Engine")
    system = json.loads(docker("info", "--format", "{{json .}}"))
    require(("Docker Desktop" in system["OperatingSystem"]) == (os.name == "nt"), "Unexpected daemon filesystem")
    require(system["OSType"] == "linux" and system["ID"], "Unverified Docker engine")
    return context, endpoint, system["ID"]


def host_source(raw):
    if not isinstance(raw, str) or not raw or chr(0) in raw:
        return None
    if os.name == "nt":
        # Only the Desktop VM drive form observed on this engine, or a native drive path.
        match = re.fullmatch(r"/run/desktop/mnt/host/([a-z])/(.+)", raw)
        if match:
            raw = match[1] + ":/" + match[2]
        if not re.match(r"^[A-Za-z]:[/\\]", raw):
            return None
        parts = re.split(r"[/\\]", raw[3:])
        if any(p.endswith((" ", ".")) or ":" in p for p in parts if p != "."):
            return None
    elif not raw.startswith("/") or raw.startswith("//") or chr(92) in raw:
        return None
    path = Path(raw)
    return path if path.is_absolute() and ".." not in path.parts else None


def object_id(path, directory):
    # Reject links and Windows reparse points in every component, including the leaf.
    if not path.is_absolute() or ".." in path.parts:
        raise ValueError("Expected absolute operator path")
    for part in (*reversed(path.parents), path):
        info = part.lstat()
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise ValueError("Indirect operator path")
    if not (stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode)) or not info.st_ino:
        raise ValueError("Unexpected filesystem object")
    return info.st_dev, info.st_ino


def mount_path(mount, expected, directory):
    actual = host_source(mount.get("Source"))
    if actual is None:
        return False
    try:
        return object_id(actual, directory) == object_id(expected, directory) and actual.samefile(expected)
    except (OSError, ValueError):
        return False


MOUNTS = {"/run/gate-b": ("session", True, False),
          "/run/gate-b-ledger": ("ledger", True, True),
          "/run/gate-b-keys.properties": ("keys.private.properties", False, False)}


def checked_mounts(backend, session_dir="session"):
    host = backend.get("HostConfig", {})
    require(not host.get("Tmpfs") and not host.get("VolumesFrom"), "Unexpected additional mount source")
    mounts = backend["Mounts"]
    require(len(mounts) == len(MOUNTS) and {m["Destination"] for m in mounts} == set(MOUNTS),
            "Unexpected backend mount set")
    identities = {}
    for m in mounts:
        name, directory, writable = MOUNTS[m["Destination"]]
        path = OP / (session_dir if name == "session" else name)
        require(m["Type"] == "bind" and m["RW"] is writable and mount_path(m, path, directory),
                "Unverified operator bind mount")
        identities[name] = object_id(path, directory)
    return identities


def container_file(container, path, maximum):
    raw = docker("cp", container + ":" + path, "-")
    with tarfile.open(fileobj=io.BytesIO(raw)) as archive:
        members = archive.getmembers()
        require(len(members) == 1 and members[0].isreg() and 0 <= members[0].size <= maximum,
                "Unexpected operator file in container")
        return archive.extractfile(members[0]).read()


def checked_inputs(backend, session_dir="session"):
    result = {"mounts": checked_mounts(backend, session_dir)}
    for entry in (OP / "ledger").iterdir():
        object_id(entry, False)
    require(not os.path.lexists(OP / session_dir / "approval.json"), "Approval destination already occupied")
    for rel, target in (("session/review.json", "/run/gate-b/review.json"),
                        ("keys.private.properties", "/run/gate-b-keys.properties")):
        path = OP / session_dir / "review.json" if rel == "session/review.json" else OP / rel
        identity = object_id(path, False)
        require(path.stat().st_size <= 16384, "Unexpected operator input size")
        data = path.read_bytes()
        require(container_file(backend["Id"], target, 16384) == data, "Mounted input differs from host")
        result[rel] = identity, hashlib.sha256(data).digest()
    return result


def check_ledger_visibility(container):
    # A stopped container sees the fresh nonce only if its bind resolves into this ledger.
    with tempfile.NamedTemporaryFile(dir=OP/"ledger", prefix=".mount-check-", delete=False) as stream:
        probe = Path(stream.name)
        nonce = os.urandom(32)
        stream.write(nonce)
    try:
        require(container_file(container, "/run/gate-b-ledger/" + probe.name, 32) == nonce,
                "Ledger is not shared with the stopped backend")
    finally:
        probe.unlink()


def write_new(path, text):
    with path.open("x", encoding="utf8", newline="\n") as output:
        output.write(text)


def multi_permit(session, resume):
    directions = {"005930": ["SELL"] if resume else ["BUY", "SELL"], "000660": ["BUY", "SELL"]}
    return {"session": dict(session, symbol="MULTI_KRX", snapshots=2), "quantity": 1,
            "maxFills": sum(map(len, directions.values())), "directions": directions}


def day_limits(raw, final_profile=None):
    """Operator-selected ceilings. These numbers do not assert a provider entitlement."""
    row = json.loads(raw)
    require(set(row) == {"dailyCaps", "spacingMillis", "authCooldownMillis", "quantity", "maxFills", "connections"},
            "Incomplete reviewed trading-day limits")
    caps = row["dailyCaps"]
    require(isinstance(caps, dict) and set(caps) == {"TOKEN", "APPROVAL", "REST", "CONNECT", "REGISTER"},
            "Incomplete account budget")
    require(type(row["maxFills"]) is int and (row["maxFills"]==0 if final_profile=="FINAL_LIVE_A" else 0<row["maxFills"]<=2147483647)
            and all(type(n) is int and 0 < n <= 2147483647 for n in [*caps.values(), *(v for k,v in row.items() if k not in ("dailyCaps","maxFills"))])
            and 1 <= row["connections"] <= min(4, caps["CONNECT"])
            and caps["REGISTER"] >= 6 and row["authCooldownMillis"] >= row["spacingMillis"] >= 1000,
            "Invalid reviewed limits")
    if final_profile:
        observe = final_profile=="FINAL_LIVE_A"
        require(row["quantity"]==1 and row["maxFills"]==(0 if observe else 4) and row["connections"]==(2 if observe else 1)
                and caps["REST"]>=4 and caps["REGISTER"]>=6*row["connections"],"Final session limits differ")
    return row


def fill_fingerprint(row):
    return hashlib.sha256(json.dumps(row, sort_keys=True, separators=(",", ":"), allow_nan=False).encode()).hexdigest()


def verify_resume(sql, previous, account, server, sid, image, jar):
    previous = str(uuid.UUID(previous))
    account = str(uuid.UUID(account))
    require(previous != sid, "Resume requires a fresh session")
    old_file = OP / "session/approval.json"
    object_id(old_file, False)
    prior = json.loads(old_file.read_bytes())
    grant = prior["session"]
    require(prior == multi_permit(grant, False) and grant["id"] == previous and grant["account"] == account
            and grant["mysqlUuid"] == server and grant["image"] == image and grant["jarSha256"] == jar
            and grant["environment"] == "REAL" and grant["policy"] == "QUOTE_SIMULATION"
            and grant["market"] == "KRX", "Previous grant binding differs")
    for name in ("paper-" + previous + ".used", "stop-" + previous):
        object_id(OP / "ledger" / name, False)
    baseline = OP/"attempts"/sid/"baseline.json"
    object_id(baseline, False)
    binding = json.loads(baseline.read_bytes())
    require((binding["session"],binding["previous"],binding["account"],binding["db"]) ==
            (sid,previous,account,server), "Frozen account binding differs")
    require(sql("SELECT COUNT(*) FROM paper_accounts") == "1"
            and sql("SELECT COUNT(*) FROM paper_fills") == "1"
            and sql("SELECT COUNT(*) FROM paper_positions") == "1", "Unexpected resume ledger")
    # One statement ties the original fill, position and current cash to the bound account.
    check = f"""SELECT COUNT(*) FROM paper_accounts a JOIN paper_fills f USING(account_id)
        JOIN paper_positions p ON p.account_id=a.account_id AND p.symbol=f.symbol
        WHERE a.account_id='{account}' AND f.symbol='005930' AND f.side='BUY' AND f.quantity=1
        AND f.price>0 AND f.gross=f.price AND f.fee=0 AND f.realized_delta=0 AND f.disposed_cost=0
        AND f.price_source='KIS' AND f.feed_environment='REAL' AND f.execution_policy='QUOTE_SIMULATION'
        AND LENGTH(f.request_key)>0 AND LENGTH(f.generation)>0 AND a.shares=1 AND p.shares=1
        AND a.cost_basis=f.price AND p.cost_basis=f.price AND a.realized=0 AND p.realized=0
        AND a.cash=50000000-f.gross"""
    require(sql(check) == "1", "Original fill and portfolio do not reconcile")
    original = json.loads(sql(f"""SELECT JSON_OBJECT('id',fill_id,'k',CONVERT(request_key USING utf8mb4),
        's',symbol,'dir',side,'qty',quantity,'price',price,'gross',gross,'fee',fee,'disposed',disposed_cost,
        'delta',realized_delta,'source',price_source,'env',feed_environment,'gen',generation,'v',state_version,
        'r',received_at,'t',source_time,'d',decided_at,'size',available_quantity,'policy',execution_policy)
        FROM paper_fills WHERE account_id='{account}'"""))
    require(fill_fingerprint(original) == binding["initialFill"] and original["gen"] == binding["previousGeneration"]
            and dt.datetime.fromisoformat(grant["start"]).timestamp()*1000 <= original["d"]
            < dt.datetime.fromisoformat(grant["end"]).timestamp()*1000, "Original confirmed fill differs")
    require(sql("SELECT COUNT(*) FROM paper_quote_sessions WHERE environment='REAL' AND claimed=TRUE "
                "AND symbol IN ('005930','000660')") == "2", "Previous feed claims missing")

def verify_legacy_schema(listing, source_db, stopped, v10_release):
    tables = {line[:-4] for line in listing if line.endswith(".ibd")}
    expected = set("accounts holdings orders stocks users user_role_audit paper_accounts paper_fills paper_quote_sessions "
                   "paper_schedule_checks stock_catalog stock_catalog_state paper_positions paper_watchlist".split())
    require("server-uuid="+source_db in listing and tables == expected, "Cold legacy DB identity or schema differs")
    require(max(int(n) for n in listing if n.isdecimal()) <= int(stopped.timestamp()) and stopped < v10_release,
            "Legacy storage changed after shutdown or deployment history is ambiguous")


def legacy_evidence(mysql, backend, volume):
    """Inspect the frozen Compose V9 installation and its archived local sessions offline."""
    archive_root = ROOT / "docs/phase06a"
    receipts = {}
    def receipt(name):
        raw = final.read_checked(archive_root/name, object_id)
        receipts[name] = hashlib.sha256(raw).hexdigest()
        return json.loads(raw)

    binding = receipt("live03/bindings.json")
    require(mysql["State"]["Status"] == backend["State"]["Status"] == "exited"
            and backend["Image"] == binding["backend"]
            and docker("ps","-aq","--no-trunc","--filter","volume="+volume).decode().split()==[mysql["Id"]],
            "Legacy source must remain frozen and exclusive")
    mounts = [m["Destination"] for m in mysql["Mounts"] if m["Destination"].startswith("/docker-entrypoint-initdb.d/")]
    require(sorted(path.split("/")[-1][:2] for path in mounts) == [f"{v:02}" for v in range(10)],
            "Legacy database bootstrap was not V9")
    with tarfile.open(fileobj=io.BytesIO(docker("cp",backend["Id"]+":/app/app.jar","-"))) as bundle:
        member, = bundle.getmembers()
        jar = bundle.extractfile(member).read()
    require(hashlib.sha256(jar).hexdigest()==binding["jar"], "Legacy executing release differs")
    with zipfile.ZipFile(io.BytesIO(jar)) as binary:
        versions = {int(m[1]) for p in binary.namelist()
                    if (m:=re.fullmatch(r"BOOT-INF/classes/db/migration/V(\d+)__[^/]+\.sql",p))}
        require(versions == set(range(10)) and not any(p.endswith(("/RestrictionJournal.class","/ProviderDayBudget.class"))
                for p in binary.namelist()), "Legacy binary contains a different ledger contract")
    # The old MySQL stays stopped. No SQL server or DB entrypoint runs on the protected volume.
    listing = docker("run","--rm","--pull=never","--network","none","--read-only","--log-driver","none","--tmpfs","/var/lib/mysql",
                     "--mount","type=volume,source="+volume+",target=/reference,readonly",
                     "--entrypoint","sh",mysql["Image"],"-ec",
                     "set -e; stat -c %Z /reference/allinone_demo /reference/mysql.ibd /reference/allinone_demo/*.ibd; "
                     "cat /reference/auto.cnf; ls -1A /reference/allinone_demo").decode().splitlines()
    stopped = dt.datetime.fromisoformat(mysql["State"]["FinishedAt"].replace("Z","+00:00"))
    introduction = receipt("continuity/closeout/final-release.json")
    introduced = docker("image","inspect","--format","{{.Created}}",introduction["images"]["backend"]["image"]).decode().strip()
    verify_legacy_schema(listing,binding["db"],stopped,dt.datetime.fromisoformat(introduced.replace("Z","+00:00")))
    previous = receipt("continuity/closeout/protected-after.json")
    probe_anchor = receipt("market-state-probe/after.json")
    require(all(previous[k]==probe_anchor[k] for k in ("dedicatedLedgerDigest","markerDigest","protectedDbDigest"))
            and previous["financeOff"] and previous["sourceCredentialMatches"], "Historical custody evidence differs")
    source_ledger = MULTI_OPERATOR/"ledger"
    sid = str(uuid.UUID(binding["session"]))
    approved = MULTI_OPERATOR/"session/approval.json"
    markers = [approved, source_ledger/f"paper-{sid}.used", source_ledger/f"stop-{sid}"]
    marker_hashes = {p.name:hashlib.sha256(final.read_checked(p,object_id)).hexdigest() for p in markers}
    prior_digest = hashlib.sha256(json.dumps(marker_hashes,sort_keys=True,separators=(",",":")).encode()).hexdigest()
    permitted = {"backend.lock","mysql.uuid","volumes.json",markers[1].name,markers[2].name,
                 final.SEAL,"final-control-export.json","final-transfer.used"}
    require(prior_digest==previous["markerDigest"] and not ({p.name for p in source_ledger.iterdir()}-permitted)
            and not os.path.lexists(MULTI_OPERATOR/"sessions"),"Legacy use differs from the archived pre-V10 session")
    off = receipt("live03/off.json")
    require(off["usedMarker"] and off["stopMarker"] and off["kisOff"], "Legacy grant closure is unverified")
    display = receipt("sessions/20261209-final.json")
    trade = receipt("live03/operations.json")
    end = receipt("live03/shutdown.json")
    probe = receipt("market-state-probe/run-20261209/connection/evidence/probe.json")
    require(display["credentialOff"] and not display["activeKisMountsOrNetworks"] and
            trade["calls"] == end["calls"] and probe["socket"]["closed"] and not probe["socket"]["failed"],
            "Past provider sessions were not fully accounted for")
    # The pre-V10 display runner recorded WS counts in the signed-off human report.
    report = final.read_checked(archive_root/"sessions/20261209-report.md",object_id)
    receipts["sessions/20261209-report.md"] = hashlib.sha256(report).hexdigest()
    line, = [s for s in report.decode().splitlines() if s.startswith("| LIVE-01 |")]
    ws = re.search(r"공급자 연결 (\d+)/\d+, 등록 (\d+)/\d+, 재접속 0",line)
    require(ws is not None, "Historical display connection counts missing")
    acknowledged = receipt("live03/ready.json")["acknowledgedChannels"]
    require(acknowledged == end["attempts"], "Historical finance subscription evidence differs")
    totals = {"TOKEN": display["totalTokenRequests"], "APPROVAL":display["totalApprovalRequests"],
              "REST":display["totalMarketRest"],"CONNECT":int(ws[1]),"REGISTER":int(ws[2])}
    for counts in (trade["calls"],probe["calls"]):
        for name,n in counts.items():
            kind = name.partition("/")[0]
            totals[kind if kind in ("TOKEN","APPROVAL") else "REST"] += n
    totals["CONNECT"] += trade["connectionAttempts"] + probe["connections"]
    totals["REGISTER"] += acknowledged + len(probe["socket"]["registrationAttempts"])
    finished = dt.datetime.fromisoformat(probe["endedAt"].replace("Z","+00:00"))
    # Round the last session end UP to the next millisecond as a conservative cooldown bound.
    bound = int(finished.timestamp()*1000)+1
    date = finished.astimezone(KST).date().isoformat()
    masks = {}
    for symbol in final.SYMBOLS:
        fields = probe["restFields"]["PRICE/"+symbol]
        halt = (fields["temp_stop_yn"]=="Y" or fields["trht_yn"]=="Y" or
                probe["socket"]["fields"][symbol+"/H0STCNT0/halt"]=="Y")
        # Non-empty VI history or an unclassified status event requires a reviewed veto.
        unresolved = (probe["restFields"]["VI_HISTORY/"+symbol]["rows"]>0 or
                      probe["socket"]["framesByRecord"][symbol+"/H0STMKO0"]>0)
        active = probe["restFields"]["VI_HISTORY/"+symbol]["currentVi"] == "ACTIVE"
        masks[symbol] = int(halt) | (2 if active else 0) | (8 if unresolved else 0)
    return dict(schema="PRE_V10", sourceDb=binding["db"], predecessor=MULTI_PROJECT, legacyJar=binding["jar"],
                legacyImage=binding["backend"], receipts=receipts, historicalMaskFloor=masks,
                stoppedAt=mysql["State"]["FinishedAt"],v10ReleaseCreatedAt=introduced,
                databaseContainer=mysql["Id"],volume=volume,storageListingSha256=hashlib.sha256("\n".join(listing).encode()).hexdigest(),
                usageFloor=[[date,k,n,bound] for k,n in sorted(totals.items())])


def main(now=None):
    parser = argparse.ArgumentParser(description=__doc__,allow_abbrev=False)
    for arg in ("date","id","account","image","frontend-image","jar","until"):
        parser.add_argument("--"+arg, required=True)
    profiles = parser.add_mutually_exclusive_group()
    profiles.add_argument("--multi-symbol", action="store_true", help="First two-symbol rehearsal")
    profiles.add_argument("--resume-from", metavar="PRIOR_UUID", help="Remaining three one-share directions on the enrolled database")
    profiles.add_argument("--trading-day", metavar="LIMITS_JSON", help="Reviewed account-wide caps, spacing and virtual order limits")
    parser.add_argument("--final-profile", choices=("FINAL_LIVE_A","FINAL_LIVE_B"), help="Bounded session on the registered final DB")
    parser.add_argument("--register-only", action="store_true", help="Transfer sealed control state without issuing a grant")
    parser.add_argument("--review-budget-only", action="store_true", help="Apply a reviewed same-day increase while all grants are closed")
    parser.add_argument("--resume-continuity", action="store_true", help="Use the six-channel policy with --resume-from")
    parser.add_argument("--prior-image")
    parser.add_argument("--prior-jar")
    parser.add_argument("--enroll-first-db", action="store_true")
    parser.add_argument("--rights-and-continuity-reviewed", action="store_true", required=True)
    args = parser.parse_args()
    sid, account = str(uuid.UUID(args.id)), str(uuid.UUID(args.account))
    require(not args.final_profile or args.trading_day, "Final profile requires reviewed day limits")
    require(not args.register_only or args.final_profile and args.enroll_first_db, "Registration requires final first enrollment")
    require(not args.review_budget_only or args.final_profile and not args.enroll_first_db and not args.register_only,
            "Budget review requires a registered final environment")
    require(not args.final_profile or args.enroll_first_db==args.register_only, "Final enrollment is separate from issuance")
    day = day_limits(args.trading_day,args.final_profile) if args.trading_day else None
    require(not args.resume_continuity or args.resume_from, "Continuity remainder requires the prior session")
    require((args.resume_continuity and args.prior_image and args.prior_jar)
            or (not args.resume_continuity and not args.prior_image and not args.prior_jar), "Prior release binding required")
    session_dir = Path("sessions") / sid if args.resume_from or day else Path("session")
    if day:
        args.multi_symbol = True
    if args.resume_from:
        require(not args.enroll_first_db and str(uuid.UUID(args.resume_from)) != sid, "Invalid resume enrollment or session")
        args.multi_symbol = True
    global PROJECT, OP
    if args.multi_symbol:
        PROJECT = MULTI_PROJECT
        OP = MULTI_OPERATOR
    if args.final_profile:
        PROJECT = final.PROJECT
        OP = ROOT / "docs/phase06a/continuity/closeout/private-final"
    require(not os.path.lexists(OP/"ledger"/final.SEAL), "Previous environment is retired")
    start = now if now is not None else dt.datetime.now(dt.timezone.utc)
    end = dt.datetime.fromisoformat(args.until)
    require(end.tzinfo and dt.timedelta(0)<end-start<=dt.timedelta(seconds=86400 if day else 600), "Invalid approval interval")
    final_seconds = 900 if args.final_profile=="FINAL_LIVE_A" else 600
    if args.final_profile:
        require(end-start<=dt.timedelta(seconds=final_seconds), "Final session exceeds ceiling")
    require(args.date == start.astimezone(KST).date().isoformat() == end.astimezone(KST).date().isoformat(), "Wrong KST date")
    if args.resume_from:
        require(dt.time(9) <= start.astimezone(KST).time() < end.astimezone(KST).time() <= dt.time(15,10),
                "Outside bounded resume window")
    engine = local_engine()
    object_id(OP/session_dir/"review.json", False)
    review_bytes = (OP/session_dir/"review.json").read_bytes()
    review=json.loads(review_bytes.decode("utf-8-sig"))
    from urllib.parse import urlsplit
    source=urlsplit(review["source"])
    require(source.scheme=="https" and source.hostname and (source.hostname=="krx.co.kr" or source.hostname.endswith(".krx.co.kr"))
            and len(source.path)>1 and not source.username and not source.password and review["market"]=="KRX"
            and review["bass_dt"]==args.date.replace("-","") and review["opnd_yn"]=="Y","Missing reviewed KRX session")
    auction,continuous,closing,finish=[dt.time.fromisoformat(review[k]) for k in ("auction","continuous","closing","end")]
    require(auction<continuous<closing<finish and continuous<=start.astimezone(KST).time() and end.astimezone(KST).time()<=closing
            and dt.datetime.fromisoformat(review["reviewedAt"])<=start and end<=dt.datetime.fromisoformat(review["expiresAt"]),
            "Outside reviewed continuous interval")
    services = {s:inspect(s) for s in ("mysql","redis","backend","frontend")}
    ids = set(docker("ps","-aq","--no-trunc","--filter","label=com.docker.compose.project="+PROJECT).decode().split())
    require(ids == {v["Id"] for v in services.values()}, "Unexpected replicas or services")
    frontend = services["frontend"]
    require(frontend["Image"]==args.frontend_image and not frontend["Mounts"],"Unexpected frontend image or mounts")
    backend = services["backend"]
    require(backend["State"]["Status"]=="created" and backend["Image"]==args.image and
            backend["Config"]["Hostname"]==backend["Id"][:12] and not backend["HostConfig"]["PublishAllPorts"]
            and backend["HostConfig"]["RestartPolicy"]["Name"] in ("no",""), "Unexpected backend or restart policy")
    image_config,=json.loads(docker("image","inspect",args.image))
    for field in ("Entrypoint","Cmd","User"):
        require((backend["Config"].get(field) or None)==(image_config["Config"].get(field) or None),"Unexpected backend launch command")
    require(not backend["HostConfig"]["Privileged"] and not backend["HostConfig"]["CapAdd"],"Unexpected privileges")
    for s,info in services.items():
        ports=info["HostConfig"]["PortBindings"] or {}
        if s=="frontend":
            require(set(ports)=={"8080/tcp"} and len(ports["8080/tcp"])==1 and ports["8080/tcp"][0]["HostIp"]=="127.0.0.1","Frontend must be loopback only")
        else:
            require(not ports,"Unapproved published port")
        networks={"mysql":{"data"},"redis":{"data"},"frontend":{"edge","web"},"backend":{"data","web","gate_b_egress"}}[s]
        require(set(info["NetworkSettings"]["Networks"])=={PROJECT+"_"+n for n in networks},"Unexpected network")
    for name in ("data","web","edge","gate_b_egress"):
        net,=json.loads(docker("network","inspect",PROJECT+"_"+name))
        internal=name in ("data","web") or (bool(args.final_profile) and name=="edge")
        require(net["Internal"]==internal and set(net["Containers"] or {})<=ids,"Unexpected network members")
    anchors={}
    for s,target in (("mysql","/var/lib/mysql"),("redis","/data")):
        info=services[s]
        mounts=[m for m in info["Mounts"] if m["RW"]]
        require(info["State"]["Health"]["Status"]=="healthy" and len(mounts)==1 and mounts[0]["Type"]=="volume"
                and mounts[0]["Name"]==PROJECT+"_"+s+"_data" and mounts[0]["Destination"]==target,"Unexpected data volume")
        volume=mounts[0]["Name"]
        users=set(docker("ps","-aq","--no-trunc","--filter","volume="+volume).decode().split())
        require(users=={info["Id"]},"Volume shared by another container")
        vol,=json.loads(docker("volume","inspect",volume))
        require(vol["Labels"]["com.docker.compose.project"]==PROJECT,"Volume belongs to another project")
        anchors[s]={"volume":volume,"created":vol["CreatedAt"]}
    original = checked_inputs(backend, session_dir)
    require(original["session/review.json"][1] == hashlib.sha256(review_bytes).digest(), "Reviewed input changed")
    # The credential-only copy cannot override the datasource, profiles or any verification setting.
    lines=[line.strip() for line in (OP/"keys.private.properties").read_text(encoding="utf-8-sig").splitlines() if line.strip()]
    require(len(lines)==2 and all("=" in line and not line.endswith(chr(92)) and line.partition("=")[2].strip() for line in lines)
            and {line.partition("=")[0] for line in lines}=={"kis.readonly.app-key","kis.readonly.app-secret"},"Expected two credential properties")
    env=dict(line.split("=",1) for line in backend["Config"]["Env"])
    base_env={v.partition("=")[0]:v.partition("=")[2] for v in image_config["Config"]["Env"]}
    require(all(env.get(k)==v for k,v in base_env.items()) and set(env)-set(base_env)==
            {"JWT_SECRET","MYSQL_PASSWORD","DEMO_ORIGIN","SERVICE_SURFACE","SPRING_CONFIG_ADDITIONAL_LOCATION","SPRING_APPLICATION_JSON"}
            and env["SERVICE_SURFACE"]=="PAPER",
            "Unexpected backend environment")
    port=frontend["HostConfig"]["PortBindings"]["8080/tcp"][0]["HostPort"]
    require(set(env["DEMO_ORIGIN"].split(","))=={"http://localhost:"+port,"http://127.0.0.1:"+port},"Unexpected browser origins")
    require(env["SPRING_CONFIG_ADDITIONAL_LOCATION"]=="file:/run/gate-b-keys.properties","Unexpected secret location")
    config=json.loads(env["SPRING_APPLICATION_JSON"])
    required={"paper":{"policy":"QUOTE_SIMULATION","gate-b":{"image":args.image}},
              "kis":{"readonly":{"enabled":True,"environment":"REAL","symbol":"005930","gate-a":True,"gate-b":True,
              "session-seconds":600,"rest-budget":2,"websocket":True,"allow-plaintext-websocket":True,
              "gate-date":args.date,"gate-session-id":sid,"gate-control-dir":"/run/gate-b-ledger",
              "reviewed-day-file":"/run/gate-b/review.json"}}}
    if args.multi_symbol:
        required["paper"]["financial-symbols"]="005930,000660"
        required["kis"]["readonly"].update({"gate-a":False,"gate-b":False,"multi-symbol":True,"multi-execution":True,
            "multi-max-connections":1,"review-symbols":"005930,000660","rest-budget":4})
    if day or args.resume_continuity:
        required["kis"]["readonly"]["quote-continuity"]=True
    if day:
        required["kis"]["readonly"].update({"day-operation":True,"session-seconds":86400,
            "multi-max-connections":day["connections"],"rest-budget":day["dailyCaps"]["REST"]})
    if args.final_profile:
        required["kis"]["readonly"].update({"final-profile":args.final_profile,"session-seconds":final_seconds,"rest-budget":4})
    require(config==required,"Unexpected provider or application configuration")
    # Hash the bytes in this exact, stopped container, without starting its entrypoint.
    tar=docker("cp",backend["Id"]+":/app/app.jar","-")
    with tarfile.open(fileobj=io.BytesIO(tar)) as archive:
        member,=archive.getmembers()
        require(hashlib.file_digest(archive.extractfile(member),"sha256").hexdigest()==args.jar,"JAR digest differs")
    mysql=services["mysql"]["Id"]
    def sql(statement):
        return docker("exec",mysql,"sh","-c",'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -udemo -NB allinone_demo -e "$1"',"mysql",statement).decode().strip()
    server=str(uuid.UUID(sql("SELECT @@server_uuid")))
    require(sql("SELECT COUNT(*) FROM paper_accounts WHERE account_id='"+account+"'")=="1","Unknown isolated virtual account")
    require(sql("SELECT COUNT(*) FROM paper_schedule_checks WHERE environment='REAL' AND market='KRX' AND trade_day='"
                +args.date+"' AND resolved_by IS NULL AND outcome IN ('PENDING','CONFLICT')")=="0","Unresolved calendar check")
    anchor=OP/"ledger/mysql.uuid"
    def recheck():
        require(not os.path.lexists(OP/"ledger"/final.SEAL), "Retired environment")
        current = inspect("backend")
        require(local_engine() == engine and current["Id"] == backend["Id"] and current["State"]["Status"] == "created"
                and checked_inputs(current, session_dir) == original, "Operator inputs or stopped backend changed")
        check_ledger_visibility(current["Id"])

    recheck()
    if args.final_profile:
        prior = MULTI_OPERATOR/"ledger"
        origin = json.loads(final.read_checked(OP/"identity.json",object_id))
        require((origin["project"],origin["db"],origin["account"])==(PROJECT,server,account),"Independent account identity differs")
        predecessor_keys=final.read_checked(MULTI_OPERATOR/"keys.private.properties",object_id).decode("utf-8-sig")
        previous_key=dict(line.strip().split("=",1) for line in predecessor_keys.splitlines() if line.strip())["kis.readonly.app-key"]
        provider_key=dict(line.split("=",1) for line in lines)["kis.readonly.app-key"]
        require(previous_key==provider_key, "Provider credential identity differs")
        old_backend, = json.loads(docker("inspect",MULTI_PROJECT+"-backend-1"))
        require(old_backend["Config"]["Labels"]["com.docker.compose.project"]==MULTI_PROJECT
                and old_backend["State"]["Status"] in ("created","exited"),"Predecessor must be quiescent")
        final.check_previous_permits(MULTI_OPERATOR,object_id)
        require(sql("SELECT COUNT(*) FROM stock_catalog WHERE code IN ('005930','000660') AND active=1 AND market='KOSPI' AND product='COMMON'")=="2",
                "Final symbol catalog differs")
        if args.register_only:
            require(sql("SELECT COUNT(*) FROM paper_accounts a JOIN users u ON u.user_id=a.user_id WHERE "
                        f"a.account_id='{account}' AND u.role='USER' AND a.cash=50000000 AND a.shares=0 AND a.cost_basis=0 AND a.realized=0")=="1",
                    "Initial independent account differs")
        identity=dict(project=PROJECT,mysqlUuid=server,account=account,image=args.image,frontendImage=args.frontend_image,
                      jarSha256=args.jar,engine=list(engine),volumes=anchors,
                      hostLedger=list(object_id(OP/"ledger",True)),operator=list(object_id(OP,True)),
                      providerKeyHash=hashlib.sha256(provider_key.encode()).hexdigest())
        previous_mysql,=json.loads(docker("inspect",MULTI_PROJECT+"-mysql-1"))
        original_volumes=json.loads(final.read_checked(prior/"volumes.json",object_id))
        source_mounts=[m for m in previous_mysql["Mounts"] if m["Destination"]=="/var/lib/mysql"]
        require(previous_mysql["Config"]["Labels"]["com.docker.compose.project"]==MULTI_PROJECT
                and len(source_mounts)==1 and source_mounts[0]["Type"]=="volume"
                and source_mounts[0]["Name"]==MULTI_PROJECT+"_mysql_data","Predecessor storage changed")
        volume,=json.loads(docker("volume","inspect",source_mounts[0]["Name"]))
        require(original_volumes["mysql"]=={"volume":volume["Name"],"created":volume["CreatedAt"]},"Frozen volume differs")
        def source_sql(statement):
            require(statement.startswith("SELECT "),"Source is read-only")
            return docker("exec",previous_mysql["Id"],"sh","-c",'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -udemo -NB allinone_demo -e "$1"',
                          "mysql","START TRANSACTION READ ONLY;"+statement+";ROLLBACK").decode().strip()
        origin_limits=day
        amendment=args.review_budget_only or any((OP/"ledger").glob("final-day-"+args.date+"-*.json"))
        if not args.register_only:
            require(not any(os.path.lexists(OP/"ledger"/n) for n in ("final-budget.pending","final-budget-review.pending")),
                    "Pending budget transition")
        if amendment:
            original_usage=json.loads(final.read_checked(OP/"reviewed-provider-usage.json",object_id))
            origin_limits=dict(day,dailyCaps=budgets.day_caps(original_usage["budgets"],args.date))
        final.registration(prior,OP/"ledger",identity,args.date,sql,object_id,args.enroll_first_db,source_sql,
                           legacy_facts=lambda: legacy_evidence(previous_mysql,old_backend,volume["Name"]),
                           now_ms=int(start.timestamp()*1000),session_end=int(end.timestamp()*1000),limits=origin_limits)
        if args.register_only:
            print("Verified control state registered; no financial permit created.")
            return
        final.check_previous_permits(OP,object_id)
    if day or args.resume_continuity:
        for symbol in ("005930","000660"):
            claimed = sql(f"SELECT COUNT(*) FROM paper_quote_sessions WHERE environment='REAL' AND symbol='{symbol}' AND claimed=TRUE")
            prior_fills = sql(f"SELECT COUNT(*) FROM paper_fills WHERE symbol='{symbol}'")
            if claimed != "0" or prior_fills != "0" or args.resume_continuity:
                witness = OP/"ledger"/f"restrictions-REAL-{symbol}.sha256"
                object_id(witness,False)
                digest = sql(f"SELECT digest FROM paper_restriction_events WHERE environment='REAL' AND symbol='{symbol}' ORDER BY revision DESC LIMIT 1")
                require(re.fullmatch("[a-f0-9]{64}",digest) and witness.read_text()==digest
                        and all(not os.path.lexists(str(witness)+ext) for ext in (".open",".pending")),
                        "Missing or incomplete continuity history")
    if args.final_profile and amendment:
        budgets.control(prior,OP/"ledger",identity,args.date,day,OP/session_dir,sql,object_id,
                        int(start.timestamp()*1000),args.review_budget_only,recheck)
        if args.review_budget_only:
            print("Reviewed same-day budget amendment reconciled; no permit issued.")
            return
    if day:
        rows = sql("SELECT operation,approved_limit FROM paper_provider_budget WHERE trade_day='"+args.date+"'")
        require(dict((k,int(v)) for k,v in (r.split("\t") for r in rows.splitlines()))==day["dailyCaps"],
                "Day budget has not been independently reconciled and provisioned")
    if args.enroll_first_db and not args.final_profile:
        require(not any((OP/"ledger").iterdir()),"Existing ledger cannot be enrolled again")
        write_new(anchor,server+"\n")
        write_new(OP/"ledger/volumes.json",json.dumps(anchors))
    object_id(anchor, False)
    object_id(OP/"ledger/volumes.json", False)
    require(json.loads((OP/"ledger/volumes.json").read_text())==anchors,"Persistent volume identity changed")
    require(anchor.read_text().strip()==server,"Persistent database identity changed")
    require(not any((OP/"ledger"/(p+sid+".used")).exists() for p in ("paper-","session-")),"Consumed session")
    require(not os.path.lexists(OP/"ledger"/("stop-"+sid)), "Revoked session")
    permit=dict(id=sid,day=args.date,start=start.isoformat(),end=end.isoformat(),environment="REAL",market="KRX",
                symbol="005930",policy="QUOTE_SIMULATION",container=backend["Id"][:12],image=args.image,jarSha256=args.jar,
                mysqlUuid=server,account=account,rightsScope="LOCAL_DERIVED_FILLS",
                calendarContinuity="REVIEWED_NO_OUTSTANDING_EXTERNAL_CHECK",snapshots=1)
    recheck()
    if args.multi_symbol:
        if args.resume_from:
            verify_resume(sql, args.resume_from, account, server, sid, args.prior_image or args.image, args.prior_jar or args.jar)
        permit = multi_permit(permit, bool(args.resume_from))
        if day:
            permit.update(quantity=day["quantity"],maxFills=day["maxFills"])
            permit=dict(grant=permit,profile=args.final_profile or "REVIEWED_TRADING_DAY",**{k:day[k] for k in ("dailyCaps","spacingMillis","authCooldownMillis")})
        elif args.resume_continuity:
            permit=dict(grant=permit,profile="REMAINDER_600",dailyCaps={},spacingMillis=1000,authCooldownMillis=0)
    approval = OP/session_dir/"approval.json"
    if args.final_profile:
        per_session=budgets.profile_caps(args.final_profile)
        require(per_session["REST"]==config["kis"]["readonly"]["rest-budget"]
                and per_session["CONNECT"]==config["kis"]["readonly"]["multi-max-connections"],"Session budget/config mismatch")
        write_new(OP/session_dir/"session-budget.json",json.dumps(dict(session=sid,profile=args.final_profile,
                  grantSha256=budgets.digest(budgets.canonical(permit)),caps=per_session)))
    serialized = json.dumps(permit)
    write_new(approval, serialized)
    if args.resume_from or day:
        # The launcher may start this container only after the issuer exits successfully.
        # Leave a failed attempt spent/revoked; never modify the old grant.
        try:
            object_id(approval, False)
            current = inspect("backend")
            require(current["Id"] == backend["Id"] and current["State"]["Status"] == "created"
                    and checked_mounts(current,session_dir) == original["mounts"]
                    and container_file(current["Id"],"/run/gate-b/approval.json",4096) == serialized.encode(),
                    "Issued file is not visible in the verified container")
        except (Exception,SystemExit):
            (OP/"ledger"/("stop-"+sid)).touch(exist_ok=True)
            raise
    print("One-use local permit prepared for the inspected stopped backend.")
if __name__=="__main__":
    if "--final-profile" in sys.argv or any(a.startswith("--final-profile=") for a in sys.argv):
        with budgets.operator_lock(ROOT/"docs/phase06a/continuity/closeout/private-final",object_id):
            main()
    else:
        main()
