"""Review a stopped, loopback-only continuous PAPER release against the existing one-way registration."""
import argparse
import hashlib
import json
import os
import re
import tempfile
import uuid

import paper_gate_b_permit as gate
import paper_final_budget as budgets
import paper_final_registration as registration


def checked_binding(backend, image, jar_hash, seal_hash):
    require = gate.require
    require(re.fullmatch(r"sha256:[a-f0-9]{64}", image) and re.fullmatch(r"[a-f0-9]{64}", jar_hash),
            "Expected reviewed release fingerprints")
    cid = backend["Id"]
    require(re.fullmatch(r"[a-f0-9]{64}", cid) and backend["Config"]["Hostname"] == cid[:12]
            and backend["State"]["Status"] == "created" and backend["Image"] == image,
            "Create the pinned backend stopped")
    require(not backend["HostConfig"]["Privileged"] and not backend["HostConfig"]["CapAdd"]
            and not backend["HostConfig"]["PublishAllPorts"] and not backend["HostConfig"]["PortBindings"],
            "Unexpected backend exposure")
    return dict(registrationSeal=seal_hash, container=cid[:12], image=image, jarSha256=jar_hash,
                scope="PERSONAL_LOCAL_DERIVED_FILLS")


def read(path):
    return registration.read_checked(path, gate.object_id)


def check_storage(ledger, target, mysql):
    """Only SELECTs on the registered database. Never reconstruct a missing witness."""
    def query(statement):
        return gate.docker("exec", mysql, "sh", "-ec",
                           'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -udemo -NB allinone_demo -e "$1"',
                           "mysql", "START TRANSACTION READ ONLY;" + statement + ";ROLLBACK").decode().strip()

    account = str(uuid.UUID(target["account"]))
    original = {key: target[key] for key in ("project", "mysqlUuid", "account", "image", "jarSha256")}
    gate.require(json.loads(read(ledger / "final-binding.json")) == original
                 and read(ledger / "mysql.uuid").decode().strip() == target["mysqlUuid"] == query("SELECT @@server_uuid")
                 and json.loads(read(ledger / "volumes.json")) == target["volumes"]
                 and query(f"SELECT COUNT(*) FROM paper_accounts WHERE account_id='{account}'") == "1",
                 "Registered database, storage or protected account differs")
    gate.require(not any(p.name.endswith((".pending", ".open")) or p.name == registration.SEAL
                         for p in ledger.iterdir()), "Unresolved operator or market state")
    rows = budgets.rows_from(query(budgets.SELECT_ROWS))
    histories, witnesses = {}, {}
    for code in registration.SYMBOLS:
        witnesses[code] = read(ledger / f"restrictions-REAL-{code}.sha256").decode()
        events = query("SELECT revision,restriction_mask,generation,observed_at,evidence_at,digest "
                       f"FROM paper_restriction_events WHERE environment='REAL' AND symbol='{code}' ORDER BY revision")
        histories[code] = []
        for row in events.splitlines():
            rev, mask, epoch, observed, evidence, digest = row.split("\t")
            histories[code].append([int(rev), int(mask), epoch, int(observed), int(evidence), digest])
    gate.require(rows, "Missing provider history")
    heads, witness = registration.checkpoint(histories, rows, witnesses, rows[-1][0])
    gate.require(read(ledger / "final-budget.sha256").decode() == witness, "Provider witness differs")
    return dict(budget=witness, restrictions=heads)


def check_frontend(info, expected):
    ports = info["HostConfig"]["PortBindings"] or {}
    gate.require(re.fullmatch(r"sha256:[0-9a-f]{64}", expected) and info["Image"] == expected
                 and not info["Mounts"] and info["State"]["Health"]["Status"] == "healthy"
                 and set(ports) == {"8080/tcp"} and len(ports["8080/tcp"]) == 1
                 and ports["8080/tcp"][0]["HostIp"] == "127.0.0.1",
                 "Frontend identity, health or exposure differs")


def previous_binding(path, binding):
    if not os.path.lexists(path):
        return None
    raw = read(path)
    current = json.loads(raw)
    gate.require(set(current) == set(binding) and current["registrationSeal"] == binding["registrationSeal"]
                 and current["scope"] == binding["scope"] and re.fullmatch("[0-9a-f]{12}", current["container"])
                 and re.fullmatch("sha256:[0-9a-f]{64}", current["image"])
                 and re.fullmatch("[0-9a-f]{64}", current["jarSha256"]), "Invalid previous binding")
    gate.require(current["container"] != binding["container"], "Recreate the stopped backend for every release")
    return raw.decode("ascii")


def publish(path, plan, approved, recheck):
    """Caller holds the issuer lock. Only the final rename changes service authority."""
    raw = budgets.canonical(plan)
    gate.require(approved == budgets.digest(raw), "Review this exact handoff before publication")
    receipt = path.parent.parent / f"reviewed-service-{approved}.json"
    if not os.path.lexists(receipt):
        registration.create(receipt, raw.decode("ascii"))
    gate.require(read(receipt) == raw, "Release review differs")
    temp = None
    try:
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
            temp = path.parent / f.name
            f.write(budgets.canonical(plan["binding"]))
            f.flush()
            os.fsync(f.fileno())
        gate.require(recheck() == plan, "Deployment changed after review")
        os.replace(temp, path)
    finally:
        if temp is not None:
            temp.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--image", required=True)
    parser.add_argument("--jar", required=True)
    parser.add_argument("--frontend-image", required=True)
    parser.add_argument("--approve-release", help="SHA-256 of the independently reviewed dry run")
    parser.add_argument("--write-binding", action="store_true")
    args = parser.parse_args()
    if bool(args.approve_release) != args.write_binding:
        parser.error("Use --write-binding together with --approve-release")
    gate.PROJECT = registration.PROJECT
    gate.OP = gate.ROOT / "docs/phase06a/continuity/closeout/private-final"
    ledger = gate.OP / "ledger"
    source = gate.MULTI_OPERATOR / "ledger"
    review = gate.OP / "continuous"
    out = review / "service-binding.json"

    def inspect_release():
        old = json.loads(gate.docker("inspect", gate.MULTI_PROJECT + "-backend-1"))[0]
        gate.require(old["State"]["Status"] in ("created", "exited"), "Predecessor is running")
        for directory in (gate.MULTI_OPERATOR, gate.OP):
            registration.check_previous_permits(directory, gate.object_id)
        sealed = read(source / registration.SEAL)
        digest = hashlib.sha256(sealed).hexdigest()
        origin = json.loads(sealed)
        target = origin["target"]
        export = read(source / "final-control-export.json")
        gate.require(budgets.digest(export) == origin["exportSha256"] == read(ledger / "final-origin.sha256").decode()
                     and json.loads(export)["observationGaps"] == "UNKNOWN", "Origin evidence differs")
        gate.require(target["project"] == gate.PROJECT and target["engine"] == list(gate.local_engine())
                     and target["hostLedger"] == list(gate.object_id(ledger, True))
                     and target["operator"] == list(gate.object_id(gate.OP, True))
                     and read(source / "final-transfer.used").decode() == digest
                     and json.loads(read(gate.OP / "reviewed-final-handoff.json")) == dict(sourceLedger=list(gate.object_id(source, True)),
                         targetLedger=list(gate.object_id(ledger, True)), sealSha256=digest), "Registration identity mismatch")
        services = {s: gate.inspect(s) for s in ("backend", "frontend", "mysql", "redis")}
        backend = services["backend"]
        result = checked_binding(backend, args.image, args.jar, digest)
        check_frontend(services["frontend"], args.frontend_image)
        ids = {v["Id"] for v in services.values()}
        gate.require(set(gate.docker("ps", "-aq", "--no-trunc", "--filter", "label=com.docker.compose.project="+gate.PROJECT).decode().split()) == ids,
                     "Unexpected project containers")
        image, = json.loads(gate.docker("image", "inspect", args.image))
        frontend_image, = json.loads(gate.docker("image", "inspect", args.frontend_image))
        for service, reviewed in ((backend, image), (services["frontend"], frontend_image)):
            for field in ("Entrypoint", "Cmd", "User"):
                gate.require(service["Config"].get(field) == reviewed["Config"].get(field), "Unexpected executable")
        expected = {"/run/gate-b-ledger": (ledger, True, True), "/run/paper-origin": (source, True, False),
                    "/run/paper-review": (review, True, False), "/run/gate-b-keys.properties": (gate.MULTI_OPERATOR/"keys.private.properties", False, False)}
        gate.require(len(backend["Mounts"]) == len(expected) and {m["Destination"] for m in backend["Mounts"]} == set(expected)
                     and not backend["HostConfig"].get("VolumesFrom") and not backend["HostConfig"].get("Tmpfs"),
                     "Unexpected mounts")
        for mount in backend["Mounts"]:
            path, directory, writable = expected[mount["Destination"]]
            gate.require(mount["Type"] == "bind" and mount["RW"] is writable and gate.mount_path(mount,path,directory), "Mount identity mismatch")
        for path, maximum in (("/run/gate-b-keys.properties",16384),("/run/paper-origin/final-transfer.sealed",32768)):
            local = gate.MULTI_OPERATOR/"keys.private.properties" if path.endswith(".properties") else source/registration.SEAL
            gate.require(gate.container_file(backend["Id"],path,maximum)==read(local), "Mounted origin or credentials differ")
        gate.object_id(review/"calendar",True)
        props = read(gate.MULTI_OPERATOR / "keys.private.properties").decode("utf-8-sig").splitlines()
        lines = [line.strip() for line in props if line.strip()]
        credentials = dict(line.split("=", 1) for line in lines)
        gate.require(len(lines) == 2 and set(credentials) == {"kis.readonly.app-key", "kis.readonly.app-secret"}
                     and all(value and not value.endswith(chr(92)) for value in credentials.values())
                     and budgets.digest(credentials["kis.readonly.app-key"].encode()) == target["providerKeyHash"],
                     "Provider key or configuration differs")
        environment = dict(v.split("=",1) for v in backend["Config"]["Env"] if "=" in v)
        base = dict(v.split("=",1) for v in image["Config"]["Env"])
        gate.require(base.items() <= environment.items() and set(environment) - set(base) == {
            "JWT_SECRET", "MYSQL_PASSWORD", "DEMO_ORIGIN", "SERVICE_SURFACE",
            "SPRING_CONFIG_ADDITIONAL_LOCATION", "SPRING_APPLICATION_JSON"}, "Unexpected backend overrides")
        config = json.loads(environment["SPRING_APPLICATION_JSON"])
        gate.require(config["market"]=={"mode":"DEMO","live":{"orders-enabled":False}}
                     and config["paper"]=={"policy":"QUOTE_SIMULATION","financial-symbols":"005930,000660","gate-b":{"image":args.image}}
                     and environment.get("SERVICE_SURFACE")=="PAPER"
                     and environment.get("SPRING_CONFIG_ADDITIONAL_LOCATION")=="file:/run/gate-b-keys.properties",
                     "Unexpected service configuration")
        expected_kis = {"enabled":True,"environment":"REAL","multi-symbol":True,"multi-execution":True,"quote-continuity":True,
                        "day-operation":True,"continuous-paper":True,"review-symbols":"005930,000660","websocket":True,
                        "allow-plaintext-websocket":True,"gate-control-dir":"/run/gate-b-ledger","reviewed-day-file":"/run/paper-review/calendar"}
        gate.require(config["kis"]=={"readonly":expected_kis} and set(config)=={"market","paper","kis"}, "Unexpected provider profile")
        networks = {"backend":{"data","web","paper_egress"},"mysql":{"data"},"redis":{"data"},"frontend":{"web","edge"}}
        for s, info in services.items():
            gate.require(set(info["NetworkSettings"]["Networks"]) == {gate.PROJECT+"_"+n for n in networks[s]}, "Unexpected network")
            ports = info["HostConfig"]["PortBindings"] or {}
            if s == "frontend":
                port = ports["8080/tcp"][0]["HostPort"]
                gate.require(set(environment["DEMO_ORIGIN"].split(",")) == {
                    "http://localhost:" + port, "http://127.0.0.1:" + port}, "Unexpected application origins")
            else:
                gate.require(not ports, "Unexpected published port")
        for net in set.union(*networks.values()):
            info, = json.loads(gate.docker("network", "inspect", gate.PROJECT+"_"+net))
            gate.require(info["Internal"] == (net!="paper_egress") and set(info["Containers"] or {}) <= ids, "Unreviewed network")
        for name, dest in (("mysql","/var/lib/mysql"),("redis","/data")):
            info = services[name]
            mount, = [m for m in info["Mounts"] if m["RW"]]
            volume = target["volumes"][name]
            gate.require(mount["Destination"]==dest and mount["Type"]=="volume" and mount["Name"]==volume["volume"]
                         and info["State"]["Health"]["Status"]=="healthy", "Storage binding differs")
            meta, = json.loads(gate.docker("volume","inspect",volume["volume"]))
            gate.require(meta["CreatedAt"]==volume["created"] and set(gate.docker("ps","-aq","--no-trunc","--filter",
                         "volume="+volume["volume"]).decode().split())=={info["Id"]}, "Storage changed or shared")
        gate.check_ledger_visibility(backend["Id"])
        gate.require(hashlib.sha256(gate.container_file(backend["Id"], "/app/app.jar", 192*1024*1024)).hexdigest()==args.jar,
                     "JAR differs")
        controls = check_storage(ledger, target, services["mysql"]["Id"])
        gate.require({s: gate.inspect(s)["Id"] for s in services} == {s: v["Id"] for s,v in services.items()}
                     and gate.inspect("backend")["State"]["Status"] == "created", "Container changed during review")
        return dict(binding=result, previous=previous_binding(out, result), controls=controls,
                    backendId=backend["Id"], frontendId=services["frontend"]["Id"], frontendImage=args.frontend_image)

    with budgets.operator_lock(gate.OP, gate.object_id):
        plan = inspect_release()
        if args.write_binding:
            publish(out, plan, args.approve_release, inspect_release)
            print("Reviewed local binding published. Backend remains stopped.")
        else:
            print("Review the image pair, JAR and previous binding before authorizing this digest:")
            print(budgets.digest(budgets.canonical(plan)))


if __name__ == "__main__":
    main()
