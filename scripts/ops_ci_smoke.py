"""Check the opt-in operations overlay on a disposable CI runner."""
import argparse
import http.client
import json
import os
from pathlib import Path
import ssl
import subprocess
import tempfile
import time
from uuid import UUID

from mysql_backup import backup


def check_edge(ca_file):
    def request(method, path):
        conn = (http.client.HTTPSConnection("localhost", 18443, timeout=5,
                                            context=ssl.create_default_context(cafile=ca_file))
                if ca_file else http.client.HTTPConnection("127.0.0.1", 18088, timeout=5))
        try:
            start = time.monotonic()
            conn.request(method, path, body="{}" if method == "POST" else None,
                         headers={"Content-Type": "application/json"})
            res = conn.getresponse()
            res.read()
            return res.status, res.getheader("Retry-After"), time.monotonic() - start
        finally:
            conn.close()

    assert request("GET", "/api/health")[0] == 200
    attempts = [request("POST", "/api/auth/signup") for _ in range(8)]
    assert any(status == 400 for status, _, _ in attempts)
    limited = [retry for status, retry, _ in attempts if status == 429]
    assert limited and all(retry == "20" for retry in limited)
    assert all(status in (400, 429) for status, _, _ in attempts)
    return {"responses": len(attempts), "limited": len(limited),
            "maxMs": round(max(duration for _, _, duration in attempts) * 1000)}


def check_runtime(project):
    def docker(*args):
        return subprocess.check_output(["docker", *args], text=True).strip()

    for service in ("backend", "frontend", "mysql", "redis"):
        conf = json.loads(docker("inspect", "--format", "{{json .HostConfig.LogConfig}}",
                                 f"{project}-{service}-1"))
        assert conf["Type"] == "json-file"
        assert conf["Config"]["max-size"] == "10m" and conf["Config"]["max-file"] == "3"

    identity = docker("exec", f"{project}-mysql-1", "sh", "-ec",
                      'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -BN -e "SELECT @@server_uuid"')
    with tempfile.TemporaryDirectory() as tmp:
        dest = Path(tmp) / "synthetic.sql"
        wrong = str(UUID(int=UUID(identity).int ^ 1))
        try:
            backup(project, wrong, dest)
        except ValueError as exc:
            assert str(exc) == "Database identity or table engine mismatch"
        else:
            raise AssertionError("Backup accepted the wrong server")
        assert not dest.exists()
        result = backup(project, identity, dest)
        assert result["tables"] > 0 and result["bytes"] == dest.stat().st_size > 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ca-file", type=Path)
    args = parser.parse_args()
    project = os.environ["PAPER_TEST_PROJECT"]
    if not project.startswith("aio-ci-") or os.environ.get("GITHUB_ACTIONS") != "true":
        parser.error("A disposable GitHub Actions Compose project is required")
    if not args.ca_file:
        check_runtime(project)
    print(json.dumps(check_edge(args.ca_file)))
