"""Create private local DEMO credentials. Never replace an existing file or print values."""
import base64
import os
from pathlib import Path
import secrets

root = Path(__file__).resolve().parents[1]
target = root / 'deploy' / '.env'
values = {'MYSQL_ROOT_PASSWORD': secrets.token_hex(24),
          'MYSQL_PASSWORD': secrets.token_hex(24),
          'JWT_SECRET': base64.b64encode(secrets.token_bytes(32)).decode(),
          'DEMO_PORT': '18088'}
try:
    fd = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
except FileExistsError:
    raise SystemExit('deploy/.env already exists; preserved without changes.')
with os.fdopen(fd, 'w', encoding='utf-8', newline='\n') as stream:
    stream.write('\n'.join(f'{k}={v}' for k, v in values.items()) + '\n')
print('Created deploy/.env with random local-only credentials; values not printed.')
