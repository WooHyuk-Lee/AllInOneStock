"""Exercise production permit and information paths with a loopback wire and disposable MySQL."""
import concurrent.futures as futures
import datetime as dt
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import uuid

import paper_ci as ci
from paper_multisymbol_smoke import actor, order, reconcile, seed_empty_catalog, state
from paper_smoke import api


SYMBOLS = ("005930", "000660")
BACKEND = ci.project + "-backend-1"


def docker(*args):
    return subprocess.check_output(["docker", *map(str, args)], text=True).strip()


def counts():
    return json.loads(docker("exec", BACKEND, "curl", "-fsS", "http://127.0.0.1:19044/fixture/counts"))


def wait_for(predicate, seconds=60):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if predicate():
            return True
        time.sleep(0.35)
    return False


def available(symbol):
    return api("GET", "service/market?symbol=" + symbol)[1]["buy"]["available"]


def information(check):
    def read(group):
        status, value = api("GET", "catalog/market-information/" + group)
        assert status == 200
        return value

    assert wait_for(lambda: available(SYMBOLS[1]))
    with futures.ThreadPoolExecutor(10) as workers:
        replies = list(workers.map(read, ["0001"] * 10))
    check("one physical index request", len({r["observedAt"] for r in replies}) == 1
          and counts().get("inquire-index-price") == 1)
    check("index source and precision", all(r["source"] == "SYNTHETIC" and r["status"] == "OBSERVED"
          and r["basisDate"] is None and r["rows"][0]["points"] == 1234.56
          and r["rows"][0]["rate"] == -0.19 for r in replies))
    check("KOSDAQ identity", read("1001")["rows"][0]["code"] == "1001")
    rows = read("sectors")["rows"]
    check("sector identities and rates", [r["code"] for r in rows] == ["0013","0021","0009","0018","0005"]
          and all(r["rate"] == 0.62 for r in rows))
    check("unsupported group", api("GET", "catalog/market-information/2001")[0] == 404)
    for group in ("0001", "1001", "sectors"):
        read(group)
    check("cache preserves supplemental budget", counts()["inquire-index-price"] == 2
          and counts()["inquire-index-category-price"] == 1)
    for symbol, ratio in zip(SYMBOLS, (10, 22.5)):
        status, view = api("GET", f"catalog/symbols/{symbol}/market/snapshot")
        holding = view["holding"]
        check("snapshot ownership " + symbol, status == 200 and view["source"] == "SYNTHETIC"
              and holding["code"] == symbol and holding["percent"] == ratio and holding["basisDate"] is None)
    check("financial lane remains usable", available(SYMBOLS[1]))


def successful_session(check, accounts, consumed, restart, stop):
    a, b = accounts
    initial, other = state(a[1]), state(b[1])
    check("one-use bound grant consumed", consumed.exists())
    ready = wait_for(lambda: all(available(s) for s in SYMBOLS))
    if not ready:
        reasons = [api("GET", "service/market?symbol=" + s)[1]["buy"].get("reason") for s in SYMBOLS]
        print("Synthetic lane denials", reasons, "wire counters", counts(), flush=True)
    check("both financial lanes ready", ready)
    check("one socket and four registrations", counts().get("socketOpen") == 1 and counts().get("subscribe") == 4)
    check("foreign account denied", order(b, "other", SYMBOLS[0])[0] == 422 and state(b[1]) == other)
    check("quantity cap", order(a, "two", SYMBOLS[0], 2)[0] == 422)
    check("symbol scope", order(a, "outside", "123456")[0] in (400, 422))
    check("rejections leave assets intact", state(a[1]) == initial)
    keys = ("race-a", "race-b")
    with futures.ThreadPoolExecutor(2) as workers:
        pair = list(workers.map(lambda k: order(a, k, SYMBOLS[0]), keys))
    check("one fill for competing distinct keys", sorted(r[0] for r in pair) == [200, 422])
    key, fill = next((k, v) for k, (status, v) in zip(keys, pair) if status == 200)
    check("second symbol allowed", order(a, "second", SYMBOLS[1])[0] == 200)
    settled = state(a[1])
    check("unauthorized side denied", order(a, "side", SYMBOLS[1], 1, "SELL")[0] == 422 and state(a[1]) == settled)
    check("global fill cap", order(a, "cap", SYMBOLS[0], 1, "SELL")[0] == 422 and state(a[1]) == settled)
    cash, positions = reconcile(a[1])
    check("independent cash and cost reconciliation", cash >= 0 and all(positions[s][0] == 1 for s in SYMBOLS))
    stop.touch()
    check("revocation blocks new fills", order(a, "revoked", SYMBOLS[0])[0] == 422)
    check("committed fill replay after revocation", order(a, key, SYMBOLS[0])[1]["id"] == fill["id"])
    restart()
    check("consumed permit denied after restart", not available(SYMBOLS[0]) and order(a, "restart", SYMBOLS[0])[0] == 422)
    check("restart avoids authentication and socket", not any(counts().get(k) for k in ("socketOpen","Approval","tokenP")))
    check("recovered fill and assets", order(a, key, SYMBOLS[0])[1]["id"] == fill["id"] and state(a[1]) == settled)


def exercise(mode, work, compose, accounts, image, jar, server, check):
    session = str(uuid.uuid4())
    permit, ledger = work / "session", work / "ledger"
    permit.mkdir(parents=True)
    ledger.mkdir()
    # The host runner and the unprivileged container have different UIDs.
    # Only this empty ledger is writable through the mount inside an isolated parent.
    ledger.chmod(0o733)
    (ledger / "mysql.uuid").write_text(server)
    now = dt.datetime.now(dt.timezone.utc)
    day = now.astimezone(dt.timezone(dt.timedelta(hours=9))).date().isoformat()
    end = now + dt.timedelta(seconds=90 if mode == "expiry" else 370)
    config = {"KIS_READONLY_MULTI_EXECUTION":"true", "KIS_READONLY_REST_BUDGET":"4",
              "KIS_READONLY_INFORMATION_BUDGET":"0", "KIS_READONLY_MULTI_MAX_CONNECTIONS":"1",
              "KIS_READONLY_GATE_DATE":day, "KIS_READONLY_GATE_SESSION_ID":session,
              "KIS_READONLY_GATE_CONTROL_DIR":"/run/gate-b-ledger", "PAPER_GATE_B_IMAGE":image}
    entrypoint = list(ci.inspect("backend")["Config"]["Entrypoint"])
    entrypoint[-1] = "--spring.profiles.active=catalog-wire-fixture,bounded-wire-fixture"
    overlay = work / "overlay.json"
    overlay.write_text(json.dumps({"services":{"backend":{"entrypoint":entrypoint,"environment":config,
        "volumes":[permit.as_posix()+":/run/gate-b:ro", ledger.as_posix()+":/run/gate-b-ledger:rw"]}}}))
    commands = [*compose, "-f", overlay]
    docker(*commands, "up", "--no-start", "--no-build", "--force-recreate", "--no-deps", "backend")
    container = ci.inspect("backend")
    assert container["State"]["Status"] == "created" and container["Image"] == image
    grant = dict(id=session, day=day, start=(now-dt.timedelta(seconds=1)).isoformat(), end=end.isoformat(),
                 environment="REAL", market="KRX", symbol="MULTI_KRX", policy="QUOTE_SIMULATION",
                 container=container["Id"][:12], image=("sha256:"+"0"*64 if mode=="wrong-image" else image),
                 jarSha256=jar, mysqlUuid=server, account=accounts[0][1], rightsScope="LOCAL_DERIVED_FILLS",
                 calendarContinuity="REVIEWED_NO_OUTSTANDING_EXTERNAL_CHECK", snapshots=2)
    (permit / "approval.json").write_text(json.dumps(dict(session=grant, quantity=1, maxFills=2,
                                         directions={SYMBOLS[0]:["BUY","SELL"], SYMBOLS[1]:["BUY"]})))
    stop, consumed = ledger / ("stop-"+session), ledger / ("paper-"+session+".used")

    def healthy():
        assert wait_for(lambda: ci.inspect("backend")["State"].get("Health",{}).get("Status") == "healthy", 160)

    def restart():
        docker(*commands, "restart", "backend")
        healthy()

    docker(*commands, "start", "backend")
    try:
        healthy()
        if mode == "normal":
            successful_session(check, accounts, consumed, restart, stop)
            return
        def case(name, value):
            check(mode + " " + name, value)
        if mode == "wrong-image":
            case("rejected before authentication", not consumed.exists() and not counts().get("Approval")
                 and not counts().get("socketOpen"))
        else:
            case("one-use permit consumed", consumed.exists())
            case("four subscriptions before cutoff", wait_for(lambda: counts().get("subscribe") == 4))
            if mode == "disconnect":
                docker("exec", BACKEND, "curl", "-fsS", "-X", "POST", "http://127.0.0.1:19044/fixture/disconnect")
            else:
                time.sleep(max(0, (end-dt.datetime.now(dt.timezone.utc)).total_seconds()))
            assert wait_for(lambda: not available(SYMBOLS[0]))
            case("no reconnect or repeated approval", counts().get("socketOpen") == 1 and counts().get("Approval") == 1)
        initial = state(accounts[0][1])
        case("new fill denied and assets unchanged", order(accounts[0], "cutoff", SYMBOLS[0])[0] == 422
             and state(accounts[0][1]) == initial)
    finally:
        stop.touch(exist_ok=True)
        docker(*commands, "stop", "backend")


def main(wire):
    ci.endpoint()
    backend = ci.inspect("backend")
    assert api("GET","service")[1] == {"mode":"PAPER","source":"SYNTHETIC"}
    assert all(json.loads(docker("network","inspect",n))[0]["Internal"] for n in backend["NetworkSettings"]["Networks"])
    assert not any(m["Destination"].startswith("/run/secrets") for m in backend["Mounts"])
    info, permits = {}, {}
    def record(file, results):
        return lambda name, ok: ci.record(file, results, name, ok)
    info_check = record("information-wire.json", info)
    info_check("isolated provider network", True)
    assert ci.sql("SELECT COUNT(*) FROM paper_quote_sessions WHERE claimed") == "0"
    seed_empty_catalog()
    information(info_check)
    cases = {mode: (actor(), actor()) for mode in ("normal","wrong-image","disconnect","expiry")}
    jar = docker("exec", BACKEND, "sha256sum", "/app/app.jar").split()[0]
    server = ci.sql("SELECT @@server_uuid")
    compose = ["compose","--env-file",ci.env_file,"-p",ci.project,"-f","deploy/compose.demo.yml",
               "-f","deploy/compose.paper.yml","-f","deploy/compose.paper-test.yml","-f",wire]
    with tempfile.TemporaryDirectory(prefix="aio-readiness-") as directory:
        for mode, actors in cases.items():
            exercise(mode, Path(directory)/mode, compose, actors, backend["Image"], jar, server,
                     record("bounded-wire.json", permits))
    assert len(info) == 10 and len(permits) == 27


if __name__ == "__main__":
    main(Path(sys.argv[1]).resolve(strict=True))
