"""Run the production Gate B policy and ledger against an isolated CI MySQL instance."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import datetime as dt
import time
import uuid
from paper_ci import diagnostic_actor, endpoint, env_file, inspect, out, project, root

def packaged_denial(image, net, env):
    # Start the standard entry point with synthetic keys, no permit mount, and no external route.
    credentials=dict(line.split("=",1) for line in env_file.read_text().splitlines())
    config={"paper":{"policy":"QUOTE_SIMULATION","gate-b":{"image":image}},
            "kis":{"readonly":{"gate-b":True,"gate-a":True,"enabled":True,"environment":"REAL","symbol":"005930",
                    "websocket":True,"allow-plaintext-websocket":True,"gate-control-dir":"/run/gate-b-ledger",
                    "gate-date":dt.datetime.now(dt.timezone(dt.timedelta(hours=9))).date().isoformat(),
                    "gate-session-id":str(uuid.uuid4()),"rest-budget":2,"app-key":"synthetic","app-secret":"synthetic"}}}
    env=dict(env,JWT_SECRET=credentials["JWT_SECRET"],DEMO_ORIGIN=endpoint(),SPRING_APPLICATION_JSON=json.dumps(config))
    cid=subprocess.check_output(["docker","run","-d","--pull=never","--network",net,
            "-e","MYSQL_PASSWORD","-e","JWT_SECRET","-e","DEMO_ORIGIN","-e","SPRING_APPLICATION_JSON",image],env=env,text=True).strip()
    try:
        for _ in range(90):
            health=subprocess.check_output(["docker","inspect","--format","{{.State.Health.Status}}",cid],text=True).strip()
            if health=="healthy":break
            time.sleep(1)
        assert health=="healthy","Standard JAR failed to start"
        with diagnostic_actor(endpoint()) as token:
            status=json.loads(subprocess.check_output(
                ["docker","exec","-i",cid,"curl","-fsS","-H","@-","http://127.0.0.1:8080/api/market/kis/status"],
                input=("Authorization: Bearer "+token+"\n").encode()))
        assert status["enabled"] and not status["active"] and not status["orderEnabled"]
        assert all(status[k]==0 for k in ("restAttempts","tokenAttempts","approvalAttempts","orderAttempts"))
        assert status["websocket"]["telemetry"]["connectionAttempts"]==0
        (out/"packaged-denial.json").write_text(json.dumps({"result":"PASS","image":image,"attempts":0,"websocketAttempts":0,"grantPresent":False}))
    finally:
        subprocess.run(["docker","stop","--time","15",cid],check=True,stdout=subprocess.DEVNULL)
        subprocess.run(["docker","rm",cid],check=True,stdout=subprocess.DEVNULL)


def packaged_websocket(image):
    package=Path("com/lee/AllInOneStocks/kis")
    with tempfile.TemporaryDirectory(dir=out) as scratch:
        target=Path(scratch)/package
        target.mkdir(parents=True)
        for directory in [Path(scratch),*Path(scratch).rglob("*")]:
            directory.chmod(0o755)
        for f in (root/"AllInOneStocks/build/classes/java/test"/package).glob("KisWsShutdownProbe*.class"):
            shutil.copyfile(f,target/f.name)
            (target/f.name).chmod(0o644)
        run=subprocess.run(["docker","run","--rm","--pull=never","--network","none","--read-only","--tmpfs","/tmp",
            "--mount",f"type=bind,source={Path(scratch).resolve()},target=/probe,readonly",
            "--entrypoint","java",image,"-Dloader.path=/probe","-Dloader.main=com.lee.AllInOneStocks.kis.KisWsShutdownProbe",
            "-cp","/app/app.jar","org.springframework.boot.loader.launch.PropertiesLauncher"],capture_output=True,text=True,timeout=120)
    expected=["normal","marker","expiry","partial","delay","peer-gone","late","peer-delay"]
    actual=[s.removeprefix("WS_PASS ") for s in run.stdout.splitlines() if s.startswith("WS_PASS ")]
    cases=[json.loads(s.removeprefix("WS_CASE ")) for s in run.stdout.splitlines() if s.startswith("WS_CASE ")]
    passed=run.returncode==0 and actual==expected and [case["case"] for case in cases]==expected
    (out/"websocket-shutdown.json").write_text(json.dumps({"result":"PASS" if passed else "FAIL","scenarios":actual,"cases":cases,"image":image,"network":"none"}))
    if not passed:
        for row in run.stderr.splitlines():
            if "Exception" in row or "AssertionError" in row:print(row[:200])
        raise RuntimeError("Packaged WebSocket shutdown regression failed")
    print("Packaged WebSocket peer scenarios:",len(actual))


def main():
    endpoint()
    image=inspect("backend")["Image"]
    net=project+"_data"
    network,=json.loads(subprocess.check_output(["docker","network","inspect",net]))
    if not network["Internal"]:
        raise RuntimeError("Probe requires internal network")
    env=dict(os.environ)
    passwords=dict(line.split("=",1) for line in env_file.read_text().splitlines())
    env.update(MYSQL_PASSWORD=passwords["MYSQL_PASSWORD"],PROBE_IMAGE=image)
    packaged_websocket(image)
    packaged_denial(image,net,env)
    expected={"no-grant","one-use-grant","unknown-halt","no-quantity","expired-price","pending-calendar",
              "calendar-conflict","session-size-budget","approved-buy-at-ask","repeat-direction","approved-sell-at-bid",
              "unreleased-vi","disconnected","replacement-generation","ended-grant","confirmed-replay"}
    pkg=Path("com/lee/AllInOneStocks/kis")
    with tempfile.TemporaryDirectory(dir=out) as scratch:
        target=Path(scratch)/pkg
        target.mkdir(parents=True)
        for d in [Path(scratch),*Path(scratch).rglob("*")]:
            d.chmod(0o755)
        for p in (root/"AllInOneStocks/build/classes/java/test"/pkg).glob("PaperGateBMysqlProbe*.class"):
            shutil.copyfile(p,target/p.name)
            (target/p.name).chmod(0o644)
        run=subprocess.run(["docker","run","--rm","--pull=never","--network",net,"--read-only","--tmpfs","/tmp",
            "--mount",f"type=bind,source={Path(scratch).resolve()},target=/probe,readonly",
            "-e","MYSQL_PASSWORD","-e","PROBE_IMAGE","--entrypoint","java",image,"-Dloader.path=/probe",
            "-Dloader.main=com.lee.AllInOneStocks.kis.PaperGateBMysqlProbe","-cp","/app/app.jar",
            "org.springframework.boot.loader.launch.PropertiesLauncher"],capture_output=True,text=True,env=env,timeout=120)
    checks=[s.removeprefix("GATE_B_PASS ") for s in run.stdout.splitlines() if s.startswith("GATE_B_PASS ")]
    passed=run.returncode==0 and len(checks)==len(expected) and set(checks)==expected
    result={"result":"PASS" if passed else "FAIL","image":image,"checks":checks,"expected":len(expected),
            "externalNetwork":False,"providerCalls":0}
    (out/"gate-b-mysql.json").write_text(json.dumps(result,indent=2))
    print(result["result"],len(checks),"of",len(expected))
    if not passed:
        for line in run.stderr.splitlines():
            if "Exception" in line or "AssertionError" in line:print(line.split(":",1)[0][:160])
        raise SystemExit(1)
if __name__=="__main__":
    main()
