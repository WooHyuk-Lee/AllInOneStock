"""Read-only workspace audit using disposable Git metadata (never initializes this project).

Outputs paths/rule names only, not matched content. --export copies ONLY reviewed candidates
to a new empty directory. No Git commit, real index update, or private data traversal occurs.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import shutil

ROOT = Path(__file__).resolve().parents[1]
DENIED = {'node_modules', '.gradle', 'build', 'dist', 'data', 'db_data', '.git', '.idea', '__pycache__'}

def run_audit(output, export=None):
    output.mkdir(parents=True, exist_ok=True)
    env = dict(os.environ, GIT_CONFIG_NOSYSTEM='1')
    with tempfile.TemporaryDirectory(prefix='aio-audit-') as scratch:
        metadata = Path(scratch) / 'git'
        subprocess.run(['git', 'init', '--bare', str(metadata)], check=True, capture_output=True, env=env)
        git = ['git', '--git-dir=' + str(metadata), '--work-tree=' + str(ROOT),
               '-c', 'core.excludesFile=' + os.devnull, '-c', 'core.autocrlf=false']
        paths = subprocess.check_output(git + ['ls-files', '--others', '--exclude-standard', '-z'], cwd=ROOT, env=env).decode().split('\0')
        paths = sorted(p.replace('\\', '/') for p in paths if p)
        tracked_ignored = []
        real_root = subprocess.run(['git', '-C', str(ROOT), 'rev-parse', '--show-toplevel'], capture_output=True, text=True)
        if real_root.returncode == 0 and Path(real_root.stdout.strip()).resolve() == ROOT:
            tracked = subprocess.check_output(['git', '-C', str(ROOT), 'ls-files', '-z']).decode().split('\0')
            for rel in filter(None, tracked):
                if subprocess.run(git + ['check-ignore', '-q', '--no-index', rel], cwd=ROOT, env=env).returncode == 0:
                    tracked_ignored.append(rel)
                if (ROOT / rel).is_file(): paths.append(rel)
            paths = sorted(set(paths))
        denied_examples = ['imports/kospi_code.mst.zip', 'imports/kosdaq_code.mst', 'deploy/application-local-kis.properties', 'docs/phase05g/demo.env', 'docs/PHASE05G_KIS_READONLY_VALIDATION_REPORT.md', 'docs/PHASE05E_PATCH0102_MAIN_PROMOTION_REPORT.md', 'deploy/application-local-insights.properties', 'docs/PHASE05E_MAIN_PROMOTION_REPORT.md', 'docs/PHASE05E_PATCH01_OFFICIAL_DATA_REPORT.md', '.env', 'deploy/.env', 'AllInOneStocks/src/main/resources/application-secret.yml',
            'AllInOneStocks/docker-compose.yml', 'AllInOneStocks/data/mysql.ibd', 'test/api_key.txt',
            'test/stock-trading/src/main/java/Example.java', 'db_data/table.ibd', 'backup.sql', 'backup.sql.gz',
            'backups/archive.dump', 'key.pem', 'key.p12', 'logs/auth.log', 'allinonestocks-front/node_modules/a.js',
            'AllInOneStocks/build/libs/app.jar', 'allinonestocks-front/dist/index.html', 'tmp.hprof',
            'docs/phase01/results.json', 'docs/phase04/phase04-build.log', 'AllInOneStocks/verification/phase02_probe.py',
            'PROJECT_ANALYSIS_2026-11-17.md', '.idea/workspace.xml', 'scripts/__pycache__/a.pyc',
            'dump.rdb', 'appendonly.aof', 'users.ibd', 'local.sqlite3', 'local.db', 'app.jar', 'app.war', 'server.pid',
            'docs/PHASE05G_KIS_CLOSEOUT_REMOTE_CI_REPORT.md',
            'docs/PHASE05G_KIS_MAIN_PROMOTION_REPORT.md',
            'docs/PAPER_A_MARKET_DATA_RELIABILITY_REPORT.md', 'docs/PAPER_A_CLOSEOUT_REMOTE_CI_REPORT.md', 'docs/PAPER_A_MAIN_PROMOTION_REPORT.md', 'docs/paper-a/fixture.json', 'docs/PAPER_B_INTEGRATION_REPORT.md', 'docs/paper-b/fixture.json']
        denied_examples.extend(['deploy/demo.env', 'keys.private.properties', 'outbox/session.private.json'])
        allowed_examples = ['AllInOneStocks/src/main/resources/db/migration/V0__baseline.sql',
            'AllInOneStocks/src/main/resources/db/migration/V1__users_role.sql',
            'AllInOneStocks/src/main/resources/db/migration/V2__order_idempotency.sql',
            'AllInOneStocks/gradle/wrapper/gradle-wrapper.jar', 'deploy/.env.example',
            'allinonestocks-front/package-lock.json', '.github/workflows/ci.yml', 'README.md']
        checks = []
        for p, expected in [(p, True) for p in denied_examples] + [(p, False) for p in allowed_examples]:
            ignored = subprocess.run(git + ['check-ignore', '-q', '--no-index', p], cwd=ROOT, env=env).returncode == 0
            checks.append({'path': p, 'expectedIgnored': expected, 'result': 'PASS' if ignored == expected else 'FAIL'})
        # Exercise real add selection without updating a real or temporary index.
        dry = subprocess.run(git + ['add', '--dry-run', '--all'], cwd=ROOT, env=env, capture_output=True)
        if dry.returncode: raise RuntimeError('Git dry-run failed')

    private_files, known_values, inventory, unreadable = [], set(), [], []
    for base, dirs, files in os.walk(ROOT):
        for d in dirs:
            if d in DENIED:
                inventory.append((Path(base) / d).relative_to(ROOT).as_posix())
        dirs[:] = [d for d in dirs if d not in DENIED]
        for name in files:
            p = Path(base) / name
            is_private = (name == 'api_key.txt' or name.startswith('.env') and name != '.env.example'
                          or name.startswith(('application-secret', 'application-local')) and '.example.' not in name
                          or name == 'docker-compose.yml' or 'test/stock-trading/src/main/resources/application.yml' in p.as_posix())
            if not is_private: continue
            private_files.append(p.relative_to(ROOT).as_posix())
            try: content = p.read_text(encoding='utf-8', errors='replace')
            except OSError: unreadable.append(p.relative_to(ROOT).as_posix()); continue
            for line in content.splitlines():
                m = re.search(r'(?:password|secret|app[-_]?key|app[-_]?secret|token|approval[-_]?key|fred[-_]?key|naver[-_]?(?:id|key)|ecos[-_]?key|hts[-_]?id|cano|acnt[-_]?prdt[-_]?cd)\s*[:=]\s*[\"\']?([^\s\"\'#]+)', line, re.I)
                if m and len(m[1]) >= 4 and not m[1].startswith(('$', '<')): known_values.add(m[1])
                if name == 'api_key.txt':
                    known_values.update(re.findall(r'[A-Za-z0-9_+/=.-]{20,}', line))

    findings = [{'path': p, 'rule': 'private-file-already-tracked'} for p in tracked_ignored]
    review = []
    binaries = {'.jar', '.jpg', '.png', '.ico', '.woff', '.woff2'}
    for rel in paths:
        p = ROOT / rel
        if p.is_symlink(): findings.append({'path': rel, 'rule': 'symlink-review-required'}); continue
        if p.stat().st_size > 5_000_000: findings.append({'path': rel, 'rule': 'large-file-review-required'})
        if rel == 'AllInOneStocks/gradle/wrapper/gradle-wrapper.jar' and hashlib.sha256(p.read_bytes()).hexdigest() != '7d3a4ac4de1c32b59bc6a4eb8ecb8e612ccd0cf1ae1e99f66902da64df296172':
            findings.append({'path': rel, 'rule': 'wrapper-checksum-mismatch'})
        if p.suffix in binaries:
            if rel not in {'AllInOneStocks/gradle/wrapper/gradle-wrapper.jar',
                           'docs/phase04/13-final-portfolio.jpg', 'docs/phase04/14-chart-seoul-axis.jpg'}:
                findings.append({'path': rel, 'rule': 'unreviewed-binary'})
            continue
        content = p.read_text(encoding='utf-8', errors='replace')
        for n, line in enumerate(content.splitlines(), 1):
            rules = []
            if any((len(v) >= 16 and v in line) or (len(v) < 16 and re.search(r'(?:password|secret|app[-_]?key)\s*[:=]\s*[\"\']?' + re.escape(v) + r'(?:[\"\']|$)', line, re.I)) for v in known_values): rules.append('known-private-value')
            if re.search(r'eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}', line): rules.append('jwt-pattern')
            if re.search(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----', line): rules.append('private-key')
            if re.search(r'AKIA[0-9A-Z]{16}|gh[pousr]_[A-Za-z0-9]{30,}', line): rules.append('cloud-token-pattern')
            if rel != 'scripts/publication_audit.py' and re.search(r'[A-Z]:[/\\](?:Users|Dev)[/\\]|/Users/[^/ ]+/|/home/[^/ ]+/', line): rules.append('personal-absolute-path')
            findings.extend({'path': rel, 'line': n, 'rule': rule} for rule in rules)
            # Review locations only; public fixture exceptions are explicit, not blanket secret exemptions.
            if re.search(r'(password|secret|app-key|token)\s*[:=]', line, re.I):
                review.append({'path': rel, 'line': n, 'rule': 'credential-assignment-review'})
    summary = {'candidateCount': len(paths), 'candidateBytes': sum((ROOT / p).stat().st_size for p in paths),
        'ignoreChecks': checks, 'privateConfigPaths': sorted(private_files), 'skippedPrivateDataDirectories': inventory,
        'unreadablePrivateConfigs': unreadable, 'findings': findings, 'assignmentReviewLocations': review,
        'gitDryRun': 'PASS', 'scope': 'Candidate text + known private-value comparison; DB/binary data is excluded, not dumped.',
        'result': 'PASS' if not findings and not unreadable and all(c['result'] == 'PASS' for c in checks) else 'FAIL'}
    (output / 'publication-audit.json').write_text(json.dumps(summary, indent=2), encoding='utf-8')
    (output / 'public-files.txt').write_text('\n'.join(paths) + '\n', encoding='utf-8')
    if export:
        if summary['result'] != 'PASS': raise RuntimeError('Export blocked by audit')
        if export.exists(): raise RuntimeError('Export destination must not exist')
        export.mkdir(parents=True)
        for rel in paths:
            dest = export / rel; dest.parent.mkdir(parents=True, exist_ok=True); shutil.copyfile(ROOT / rel, dest)
    print(json.dumps({'result': summary['result'], 'candidateCount': len(paths), 'findings': len(findings),
                      'ignoreChecks': len(checks), 'unreadable': len(unreadable)}))
    return summary['result'] == 'PASS'

if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--output', type=Path, default=ROOT / 'docs/phase05a')
    parser.add_argument('--export', type=Path)
    args = parser.parse_args()
    raise SystemExit(0 if run_audit(args.output, args.export) else 1)
