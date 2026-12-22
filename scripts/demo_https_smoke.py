"""Check the optional loopback TLS overlay with a caller-supplied local test CA."""
import argparse
import http.client
import json
import secrets
import ssl
from pathlib import Path
from stomp_smoke import verify


def check(ca_file, output):
    origin = "https://localhost:18443"
    redirect = http.client.HTTPConnection("localhost", 18081, timeout=8)
    redirect.request("GET", "/paper", headers={"Host": "untrusted.invalid"})
    response = redirect.getresponse()
    assert response.status == 308 and response.getheader("Location") == origin + "/paper"
    redirect.close()
    untrusted = http.client.HTTPSConnection("localhost", 18443, timeout=8, context=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT))
    try:
        untrusted.connect()
    except ssl.SSLCertVerificationError:
        pass
    else:
        raise AssertionError("An untrusted certificate was accepted")
    finally:
        untrusted.close()
    tls = ssl.create_default_context(cafile=str(ca_file))
    connection = http.client.HTTPSConnection("localhost", 18443, timeout=10, context=tls)

    def request(method, path, body=None, headers=None):
        connection.request(method, path, json.dumps(body) if body else None,
                     {"Content-Type": "application/json", **(headers or {})})
        res = connection.getresponse()
        return res.status, res.read()

    assert request("GET", "/api/health")[0] == 200
    assert json.loads(request("GET", "/ws-stomp/info")[1])["websocket"] is True
    private_route = "/api/orders"
    assert request("GET", private_route)[0] == 401
    identity = {"email": secrets.token_hex(8) + "@fixture.invalid",
                "password": secrets.token_urlsafe(24), "nickname": "TLS Fixture"}
    assert request("POST", "/api/auth/signup", identity)[0] == 200
    status, token = request("POST", "/api/auth/login", identity)
    assert status == 200
    assert request("GET", private_route, headers={"Authorization": "Bearer " + token.decode()})[0] == 200
    connection.close()
    verify(origin, output.with_suffix(".stomp.json"), ca_file)
    output.write_text(json.dumps({"redirect":308, "verifiedHostname":"localhost",
        "untrustedCertificateRejected":True,"anonymousHistory":401,"authenticatedHistory":200,"sockjs":True,
        "signup":200,"login":200,"health":200,"wssChecks":4}, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--ca-file", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    check(args.ca_file, args.output)
