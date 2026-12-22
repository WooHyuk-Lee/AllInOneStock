"""Run only against the disposable, loopback DEMO Compose project used by CI."""
import json
import secrets
import subprocess
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

from paper_ci import endpoint, inspect, out, project, sql


def verify():
    base = endpoint()
    for service in ("mysql", "redis"):
        info = inspect(service)
        mount = next(m for m in info["Mounts"] if m.get("Name") == f"{project}_{service}_data")
        assert mount["Type"] == "volume" and not any(info["NetworkSettings"]["Ports"].values())

    def request(path, body=None, token=None, key=None):
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = "Bearer " + token
        if key:
            headers["Idempotency-Key"] = key
        data = json.dumps(body).encode() if body is not None else None
        try:
            with urlopen(Request(base + "/api/" + path, data, headers), timeout=15) as res:
                return res.status, res.read()
        except HTTPError as res:
            return res.code, res.read()

    def ready():
        deadline = time.monotonic() + 100
        while time.monotonic() < deadline:
            try:
                if request("health")[0] == 200:
                    return
            except (OSError, URLError):
                pass
            time.sleep(0.5)
        raise RuntimeError("DEMO dependencies did not recover")

    status = json.loads(request("stocks/market-status")[1])
    assert status["mode"] == "DEMO" and status["liveOrdersEnabled"] is False
    login = {"email": secrets.token_hex(12) + "@fixture.invalid",
             "nickname": "Recovery", "password": secrets.token_urlsafe(32)}
    assert request("auth/signup", login)[0] == 200
    code, raw = request("auth/login", login)
    assert code == 200
    token = raw.decode()
    uid = int(sql("SELECT user_id FROM users WHERE email='" + login["email"] + "'"))
    order = {"stockCode": "D00001", "quantity": 1}

    def buy(key):
        return request("orders/buy", order, token, key)

    def ledger():
        return sql(f"""SELECT balance FROM accounts WHERE user_id={uid};
            SELECT quantity,avg_price FROM holdings WHERE user_id={uid} ORDER BY stock_code;
            SELECT order_id,price,quantity,type FROM orders WHERE user_id={uid} ORDER BY order_id""")

    assert buy("original")[0] == 200
    results = {}
    for service in ("redis", "mysql"):
        before = ledger()
        key = "during-" + service
        container = inspect(service)["Id"]
        try:
            subprocess.run(["docker","stop","-t","10",container], check=True, stdout=subprocess.DEVNULL)
            assert request("health")[0] == 503
            code, raw = buy(key)
            assert code == 503 and json.loads(raw)["code"] == "SERVICE_UNAVAILABLE"
        finally:
            subprocess.run(["docker","start",container], check=True, stdout=subprocess.DEVNULL)
            ready()
        assert before == ledger()
        assert buy("original")[0] == 200 and before == ledger()
        assert json.loads(request("orders/by-key?key="+key, token=token)[1])["outcome"] == "NOT_FOUND_YET"
        first = buy(key)
        assert first[0] == 200
        committed = ledger()
        assert buy(key) == first and committed == ledger()
        assert sql(f"SELECT COUNT(*) FROM orders WHERE user_id={uid} AND idempotency_key='{key}'") == "1"
        results[service] = {"http":503,"code":"SERVICE_UNAVAILABLE","ledgerPreserved":True,
                            "confirmedReplay":True,"retryCommittedExactlyOnce":True}
    (out / "dependency-recovery.json").write_text(json.dumps(results, indent=2))
    print("DEMO Redis and MySQL outage/recovery contracts passed")


if __name__ == "__main__":
    verify()
