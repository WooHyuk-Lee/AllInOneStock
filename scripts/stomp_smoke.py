"""Local-only raw WebSocket/STOMP probe through the production Nginx proxy (not browser E2E)."""
import argparse
import base64
import json
import os
from pathlib import Path
import socket
import struct
import ssl
from urllib.parse import urlparse

def verify(base, output, ca_file=None):
    u = urlparse(base)
    if u.hostname not in {'localhost', '127.0.0.1'} or u.scheme not in {'http','https'} or u.username or u.password:
        raise ValueError('Loopback HTTP(S) only')
    tls = ssl.create_default_context(cafile=ca_file) if u.scheme == "https" else None
    def connect(origin):
        sock = socket.create_connection((u.hostname, u.port or (443 if tls else 80)), timeout=10)
        if tls:
            sock = tls.wrap_socket(sock, server_hostname=u.hostname)
        key = base64.b64encode(os.urandom(16)).decode()
        sock.sendall((f'GET /ws-stomp/websocket HTTP/1.1\r\nHost: {u.netloc}\r\nOrigin: {origin}\r\n'
                      f'Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {key}\r\n'
                      'Sec-WebSocket-Version: 13\r\n\r\n').encode())
        header = b''
        while b'\r\n\r\n' not in header:
            part = sock.recv(1)
            if not part: raise RuntimeError('Handshake closed')
            header += part
        return sock, header.split(b'\r\n')[0]
    def send(sock, text):
        raw = text.encode(); mask = os.urandom(4); n = len(raw)
        header = bytes([0x81, 0x80 | n]) if n < 126 else bytes([0x81, 0xfe]) + struct.pack('!H', n)
        sock.sendall(header + mask + bytes(c ^ mask[i % 4] for i, c in enumerate(raw)))
    def read(sock):
        def exact(n):
            out = b''
            while len(out) < n:
                chunk = sock.recv(n-len(out))
                if not chunk: raise RuntimeError('WebSocket closed')
                out += chunk
            return out
        h = exact(2); size = h[1] & 127
        if size == 126: size = struct.unpack('!H', exact(2))[0]
        if size == 127: size = struct.unpack('!Q', exact(8))[0]
        if size > 100000: raise RuntimeError('Unexpected frame size')
        return exact(size).decode()
    checks = {}
    wrong, line = connect('http://unapproved.invalid'); wrong.close()
    assert b'403' in line, 'Unapproved Origin must be rejected'
    checks['unapproved-origin-rejected'] = 'PASS'
    sock, line = connect(base)
    try:
        assert b'101' in line
        checks['proxy-websocket-upgrade'] = 'PASS'
        send(sock, 'CONNECT\naccept-version:1.2\nhost:localhost\nheart-beat:0,0\n\n\x00')
        assert 'CONNECTED' in read(sock)
        checks['stomp-connect'] = 'PASS'
        send(sock, 'SUBSCRIBE\nid:price\ndestination:/topic/stock/D00001\nack:auto\n\n\x00')
        frame = read(sock)
        data = json.loads(frame.split('\n\n', 1)[1].strip('\x00\n'))
        assert data['code'] == 'D00001' and data['source'] == 'DEMO' and data['price'] > 0
        checks['demo-quote-through-proxy'] = 'PASS'
        send(sock, 'UNSUBSCRIBE\nid:price\n\n\x00')
        send(sock, 'DISCONNECT\n\n\x00')
    finally:
        sock.close()
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps({'result': 'PASS', 'checks': checks, 'browserMounted': False}, indent=2))
    print('STOMP proxy checks: 4 PASS')

if __name__ == '__main__':
    p = argparse.ArgumentParser(); p.add_argument('--base', default='http://127.0.0.1:18088')
    p.add_argument('--output', type=Path, default=Path('artifacts/stomp-results.json'))
    p.add_argument('--ca-file', type=Path)
    a = p.parse_args(); verify(a.base.rstrip('/'), a.output, a.ca_file)
