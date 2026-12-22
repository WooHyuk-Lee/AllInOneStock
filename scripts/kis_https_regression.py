"""Run after Gradle testClasses and the standard backend Docker build, on Linux containers."""
import argparse
from collections import Counter
import json
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = Path("com/lee/AllInOneStocks/kis")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", required=True, help="Locally built backend image name or ID")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    source = ROOT / "AllInOneStocks/build/classes/java/test" / PACKAGE
    with tempfile.TemporaryDirectory(dir=args.output.parent) as scratch:
        staging = Path(scratch).resolve() / "probe"
        target = staging / PACKAGE
        target.mkdir(parents=True)
        # The production image runs as a different non-root UID on Linux runners.
        for directory in [staging, *staging.rglob("*")]:
            directory.chmod(0o755)
        for name in ("KisHttpsProbe", "KisTlsProbe"):
            if not (source / f"{name}.class").is_file():
                raise SystemExit("Compile testClasses before running the packaged probe")
            for path in source.glob(f"{name}*.class"):
                dest = target / path.name
                shutil.copyfile(path, dest)
                dest.chmod(0o644)
        command = ["docker", "run", "--rm", "--pull=never", "--network", "none",
                   "--read-only", "--tmpfs", "/tmp", "--mount",
                   f"type=bind,source={staging},target=/probe,readonly",
                   "--entrypoint", "java", args.image, "-Dloader.path=/probe"]
        rows, tls = [], []
        for probe, arguments in (("KisHttpsProbe", []), ("KisTlsProbe", ["trusted"]), ("KisTlsProbe", ["untrusted"])):
            run = subprocess.run([*command, f"-Dloader.main=com.lee.AllInOneStocks.kis.{probe}", "-cp",
                                  "/app/app.jar", "org.springframework.boot.loader.launch.PropertiesLauncher", *arguments],
                                 text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=240)
            (tls if arguments else rows).extend(json.loads(line.removeprefix("KIS_PROBE "))
                                               for line in run.stdout.splitlines() if line.startswith("KIS_PROBE "))
            if run.returncode:
                break
    cases = Counter(row["case"] for row in rows if "case" in row)
    losses = [row for row in rows if row.get("case") == "loss"]
    ops = ("TOKEN", "APPROVAL", "PRICE", "BOOK", "HOLIDAY", "VI_HISTORY")
    passed = (run.returncode == 0 and len(rows) == 33 and sum(cases.values()) == 32
              and rows[-1].get("suite") == "PASS"
              and Counter(row["op"] for row in losses) == {op: 2 for op in ops}
              and all(row["attempts"] == row["received"] == 1 and row["result"] == "TRANSPORT_OUTCOME_UNKNOWN"
                      for row in losses)
              and tls == [{"tls": "trusted", "result": "PASS", "httpReceived": 1},
                          {"tls": "untrusted", "result": "PASS", "httpReceived": 0}])
    evidence = {"image": args.image, "result": "PASS" if passed else "FAIL", "exit": run.returncode,
                "cases": rows, "tlsChecks": tls}
    args.output.write_text(json.dumps(evidence, indent=2), encoding="utf-8")
    print(f"{evidence['result']} ({sum(cases.values())} scenarios, including {len(losses)} response losses; {len(tls)} TLS checks)")
    if not passed:
        for line in run.stdout.splitlines():
            if "AssertionError:" in line or "Exception:" in line:
                print(line[:240])
        raise SystemExit(1)


if __name__ == "__main__":
    main()
