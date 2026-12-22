"""Shared, loopback-only context for disposable MySQL PAPER integration checks."""
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile

root = Path(__file__).resolve().parents[1]
project = os.environ.get("PAPER_TEST_PROJECT", "")
if not re.fullmatch(r"aio-ci-[0-9]+", project) or not __debug__:
    raise RuntimeError("Use a disposable numeric aio-ci project and normal Python assertions")
out = Path(os.environ.get("PAPER_TEST_OUTPUT", "artifacts/paper")).resolve()
out.mkdir(parents=True, exist_ok=True)
env_file = Path(os.environ.get("PAPER_ENV_FILE", "deploy/.env")).resolve()
container = project + "-mysql-1"


def inspect(service):
    raw = subprocess.check_output(["docker", "inspect", project + "-" + service + "-1"])
    info = json.loads(raw)[0]
    labels = info["Config"]["Labels"]
    assert labels["com.docker.compose.project"] == project and labels["com.docker.compose.service"] == service
    return info


def endpoint():
    mysql = inspect("mysql")
    mount, = [m for m in mysql["Mounts"] if m["Destination"] == "/var/lib/mysql"]
    assert mount["Type"] == "volume" and mount["Name"] == project + "_mysql_data"
    ports = inspect("frontend")["NetworkSettings"]["Ports"]["8080/tcp"]
    assert len(ports) == 1 and ports[0]["HostIp"] == "127.0.0.1"
    return "http://127.0.0.1:" + str(int(ports[0]["HostPort"]))


def sql(statement, schema="allinone_demo"):
    command = ["docker", "exec", "-i", container, "sh", "-c",
               'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -NB "$1"', "mysql", schema]
    run = subprocess.run(command, input=statement.encode(), capture_output=True)
    if run.returncode:
        raise RuntimeError("Isolated MySQL statement failed")
    return run.stdout.decode().strip()


def record(file, results, name, passed):
    results[name] = "PASS" if passed else "FAIL"
    (out / file).write_text(json.dumps(results, indent=2))
    if not passed:
        raise AssertionError(name)


@contextmanager
def diagnostic_actor(base):
    """Short-lived synthetic reviewer in the verified disposable project only."""
    from urllib.request import Request, urlopen
    import secrets
    assert base.rstrip("/") == endpoint()
    email = secrets.token_hex(16) + "@diag.invalid"
    body = json.dumps(dict(email=email, password=secrets.token_hex(24), nickname="Synthetic")).encode()
    def post(action):
        with urlopen(Request(base + "/api/auth/" + action, data=body,
                             headers={"Content-Type":"application/json"}), timeout=15) as reply:
            return reply.read().decode()
    post("signup")
    token = post("login")
    assert token.count(".") == 2
    try:
        sql(f"UPDATE users SET role='ADMIN' WHERE email='{email}' AND role='USER'")
        yield token
    finally:
        sql(f"UPDATE users SET role='USER' WHERE email='{email}'")


def prepare():
    endpoint()
    package = Path("com/lee/AllInOneStocks/paper")
    source = root / "AllInOneStocks/build/classes/java/test" / package
    dest = out / "classes" / package
    dest.mkdir(parents=True, exist_ok=True)
    files = sorted(source.glob("PaperFixtureConfiguration*.class"))
    assert {p.name for p in files} == {"PaperFixtureConfiguration"+suffix+".class" for suffix in ("","$Chart","$FixtureMarket","$FixtureDay")}
    for file in files:
        shutil.copyfile(file, dest / file.name)
    wire_package = Path("com/lee/AllInOneStocks/kis")
    wire_source = root / "AllInOneStocks/build/classes/java/test" / wire_package
    wire_dest = out / "classes" / wire_package
    wire_dest.mkdir(parents=True, exist_ok=True)
    for prefix in ("CatalogWireServer", "CatalogWireFixture", "BoundedWireFixture"):
        assert (wire_source / (prefix + ".class")).is_file()
        for file in wire_source.glob(prefix + "*.class"):
            shutil.copyfile(file, wire_dest / file.name)
    controls = out / "controls"
    controls.mkdir(exist_ok=True)
    (controls / "market.properties").write_text("state=PHASE_UNKNOWN\npolicy=QUOTE_SIMULATION\nepoch=initial\n")
    # Use the image that actually serves requests rather than a host-only bootJar.
    jar = out / "app.jar"
    subprocess.run(["docker", "cp", project+"-backend-1:/app/app.jar", str(jar)], check=True)
    with zipfile.ZipFile(jar) as archive:
        names = archive.namelist()
        assert any(n.endswith("/PaperTrading.class") for n in names)
        assert any(n.endswith("/KisHttpsWire.class") for n in names)
        reactor = sorted(n.removeprefix("BOOT-INF/lib/") for n in names if n.startswith("BOOT-INF/lib/reactor-netty-"))
        assert reactor == ["reactor-netty-core-1.2.18.jar", "reactor-netty-http-1.2.18.jar"]
        assert not any(any(test in n for test in ("PaperFixtureConfiguration", "KisHttpsProbe", "KisTlsProbe", "KisWirePolicyTest",
                                                   "PaperGateBMysqlProbe", "PaperGateBTest", "KisWsShutdownProbe", "CatalogWire", "BoundedWireFixture",
                                                   "RecoveryMysqlTest", "ContinuityMysqlTest", "ContinuitySocketTest", "SyntheticPaperMysql",
                                                   "MarketStateProbe", "ProbeReads", "ProbeSocket", "ProbeFixture"))
                       or n.split("/")[-1] in {"approval.json","mysql.uuid","volumes.json"} or n.endswith((".used",".env", ".private.json", ".p12", ".jks", ".pem")) for n in names)
        payload = hashlib.sha256()
        for name in sorted(n for n in names if not n.endswith("/")):
            payload.update(name.encode() + b"\0" + hashlib.sha256(archive.read(name)).digest())
    assert not inspect("backend")["Mounts"]
    (out/"image-check.json").write_text(json.dumps({"paperClass":True,"fixtureClasses":0,"credentialMounts":0,
                                                    "kisHttpsWire":True,"reactorNetty":reactor,
                                                    "jarSha256":hashlib.sha256(jar.read_bytes()).hexdigest(),
                                                    "jarPayloadSha256":payload.hexdigest(),
                                                    "backendImage":inspect("backend")["Image"],
                                                    "frontendImage":inspect("frontend")["Image"]}))


if __name__ == "__main__":
    if sys.argv[1:] != ["prepare"]:
        raise SystemExit("Expected prepare")
    prepare()
