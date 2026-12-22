"""Export an InnoDB Compose database to a new private file. Quiesce DDL during the dump."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
from uuid import UUID


def backup(project, server_uuid, output):
    if not re.fullmatch(r"[a-z0-9][a-z0-9_-]*", project):
        raise ValueError("Invalid project name")
    if output.suffix.lower() != ".sql":
        raise ValueError("Use a .sql destination on the private backup filesystem")
    expected = str(UUID(server_uuid))
    containers = subprocess.check_output([
        "docker", "ps", "-q", "--filter", "label=com.docker.compose.project=" + project,
        "--filter", "label=com.docker.compose.service=mysql"
    ], text=True).splitlines()
    if len(containers) != 1:
        raise ValueError("Exactly one running MySQL service is required")
    if output.exists():
        raise FileExistsError("Destination already exists")
    command = ["docker", "exec", containers[0], "sh", "-ec"]
    identity_sql = ("SELECT @@server_uuid, COUNT(*), SUM(engine <> 'InnoDB') "
                    "FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE'")
    identity = subprocess.check_output(command + [
        'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -BN "$MYSQL_DATABASE" -e "$1"',
        "mysql", identity_sql], text=True).split()
    if len(identity) != 3 or identity[0] != expected or int(identity[1]) < 1 or identity[2] != "0":
        raise ValueError("Database identity or table engine mismatch")
    # The operator supplies a private encrypted destination directory (including ACLs on Windows).
    fd, name = tempfile.mkstemp(dir=output.parent, prefix=".mysql-backup-", suffix=".tmp")
    temp = Path(name)
    try:
        with os.fdopen(fd, "wb") as stream:
            subprocess.run(command + [
                'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction '
                '--quick --hex-blob --no-tablespaces --set-gtid-purged=OFF --order-by-primary "$MYSQL_DATABASE"'
            ], stdout=stream, check=True)
            stream.flush()
            os.fsync(stream.fileno())
        with temp.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        os.link(temp, output)  # Atomic and refuses to overwrite an existing backup.
        return {"bytes": output.stat().st_size, "sha256": digest, "tables": int(identity[1])}
    finally:
        temp.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True)
    parser.add_argument("--server-uuid", required=True)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    print(json.dumps(backup(args.project, args.server_uuid, args.output)))
