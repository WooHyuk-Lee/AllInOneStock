"""Rehearse the real permit writer on a newly created, never started synthetic backend."""
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import uuid
from unittest.mock import patch

import paper_gate_b_permit as permit
from paper_ci import endpoint, env_file, inspect, out, project, root, sql


def main():
    endpoint()
    engine = permit.local_engine()
    image = inspect("backend")["Image"]
    frontend = inspect("frontend")["Image"]
    jar = out / "mount-check-app.jar"
    subprocess.run(["docker", "cp", project+"-backend-1:/app/app.jar", str(jar)], check=True)
    with jar.open("rb") as stream:
        jar_hash = hashlib.file_digest(stream, "sha256").hexdigest()
    account = str(uuid.UUID(sql("SELECT account_id FROM paper_accounts ORDER BY account_id LIMIT 1")))
    scratch = Path(tempfile.mkdtemp(prefix="host-rehearsal-", dir=out))
    operator = scratch / "operator"
    ledger = operator / "ledger"
    session = operator / "session"
    ledger.mkdir(parents=True)
    session.mkdir()
    credential = operator / "keys.private.properties"
    credential.write_text("kis.readonly.app-key=synthetic\nkis.readonly.app-secret=synthetic\n")
    (session/"review.json").write_text(json.dumps({"market":"KRX","bass_dt":"20261125","opnd_yn":"Y",
        "auction":"08:30","continuous":"09:00","closing":"15:20","end":"15:30",
        "source":"https://www.krx.co.kr/example","reviewedAt":"2026-11-24T01:00:00Z","expiresAt":"2026-11-25T06:30:00Z"}))
    compose = ["docker","compose","--env-file",str(env_file),"-p",project,"-f","deploy/compose.demo.yml"]
    if os.environ.get("PAPER_TEST_NETWORK_FILE"):
        compose.extend(["-f",os.environ["PAPER_TEST_NETWORK_FILE"]])
    template = (root/"deploy/compose.paper-gate-b.yml").read_text()
    prefix = "../docs/paper-b/live-gate-b/operator/"
    overlay = scratch/"mounts.yml"
    results = {}
    local_subnet = os.environ.get("PAPER_TEST_EGRESS_SUBNET")
    if local_subnet:
        import ipaddress
        subnet=ipaddress.ip_network(local_subnet)
        assert subnet.is_private and subnet.prefixlen==28
        template=template.replace("gate_b_egress: {}", "gate_b_egress: {ipam: {config: [{subnet: "+str(subnet)+"}]}}")
    sources={"session":session,"ledger":ledger,"keys.private.properties":credential}
    def verify(name, paths, expected_denial):
        ticket = str(uuid.uuid4())
        config = template
        for key, source in paths.items():
            config = config.replace(prefix+key+":", source.as_posix()+":")
        assert prefix not in config
        overlay.write_text(config)
        env=dict(os.environ,GATE_B_IMAGE=image,GATE_B_DATE="2026-11-25",GATE_B_ID=ticket)
        subprocess.run(compose+["-f",str(overlay),"up","--no-start","--no-deps","--no-build","--pull","never",
                                "--force-recreate","backend"],env=env,check=True,capture_output=True)
        argv=["permit","--rights-and-continuity-reviewed","--date","2026-11-25","--id",ticket,"--account",account,
              "--image",image,"--frontend-image",frontend,"--jar",jar_hash,"--until","2026-11-25T01:09:00+00:00","--enroll-first-db"]
        with patch.object(permit,"OP",operator), patch.object(permit,"PROJECT",project), patch.object(sys,"argv",argv):
            try:
                permit.main(now=dt.datetime.fromisoformat("2026-11-25T01:00:00+00:00"))
            except SystemExit as exc:
                assert expected_denial and str(exc)=="Unverified operator bind mount", str(exc)
            else:
                assert not expected_denial, "Unexpected permit"
        backend=inspect("backend")
        assert backend["State"]["Status"]=="created"
        if expected_denial:
            assert not any(scratch.rglob("approval.json")) and not any(ledger.iterdir())
            results[name]="DENIED"
        else:
            assert json.loads((session/"approval.json").read_text())["container"]==backend["Id"][:12]
            assert not list(operator.rglob("*.used"))
            marker="stop-"+ticket
            marker_value=os.urandom(32)
            (ledger/marker).write_bytes(marker_value)
            assert permit.container_file(backend["Id"],"/run/gate-b-ledger/"+marker,32)==marker_value
            results[name]="APPROVED_STOPPED"
            results["stopMarkerVisible"]=True

    try:
        for key, path in sources.items():
            alternate = path.with_name(path.name.upper())
            if alternate.exists():
                assert alternate.samefile(path) and os.environ.get("REQUIRE_CASE_DISTINCT")!="1"
                alternate = path.with_name("other-"+path.name)
            if path.is_dir():
                alternate.mkdir()
                (alternate/"fixture-label").write_text("separate test directory")
            else:
                alternate.write_text("different fixture file")
            assert not path.samefile(alternate)
            verify("wrong-"+key,dict(sources,**{key:alternate}),True)
        verify("normal",sources,False)
    finally:
        subprocess.run(compose+["up","-d","--no-deps","--no-build","--pull","never","--wait","backend"],check=True)
    assert not inspect("backend")["Mounts"]
    network=project+"_gate_b_egress"
    net,=json.loads(permit.docker("network","inspect",network))
    assert net["Labels"]["com.docker.compose.project"]==project and not net["Containers"]
    permit.docker("network","rm",network)
    (out/"mount-rehearsal.json").write_text(json.dumps({"result":"PASS","checks":results,
        "platform":sys.platform,"context":engine[0],"backendStartedWithPermit":False,
        "consumedMarkers":0,"externalCalls":0},indent=2))
    print("Mount rehearsal passed on",sys.platform,"with three denied sources and a visible stop marker")


if __name__=="__main__":
    main()
