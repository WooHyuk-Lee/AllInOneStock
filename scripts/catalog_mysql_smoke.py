"""Read-only search contract checks on the loopback disposable MySQL PAPER service.

Supply a locally prepared synthetic catalog with two known active symbols. This probe
does not need an ADMIN token, download a master, or request a price.
"""
import argparse
import json
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import urlopen

from paper_ci import endpoint


def run(code, name, initials, missing, output):
    base = endpoint() + "/api/catalog"

    def get(path):
        try:
            with urlopen(base + path, timeout=8) as response:
                return response.status, json.load(response)
        except HTTPError as error:
            return error.code, None

    def search(term, **params):
        return get("/search?" + urlencode({"q": term, **params}))

    results = {}

    def check(label, condition):
        results[label] = "PASS" if condition else "FAIL"
        output.write_text(json.dumps(results, indent=2))
        if not condition:
            raise AssertionError(label)

    status, meta = get("/status")
    check("populated snapshot", status == 200 and meta["revision"] > 0)
    status, item = get("/symbols/" + code)
    check("catalog identity", status == 200 and item["name"] == name and item["active"])
    for label, term in [("exact code", code), ("exact name", name), ("initial consonants", initials)]:
        status, rows = search(term, market=item["market"])
        check(label, status == 200 and any(r["code"] == code for r in rows))
        if label != "initial consonants":
            check(label + " ranked first", rows[0]["code"] == code)
    check("case-stable rank", search(code.lower()) == search(code))
    check("empty query", search("  ") == (200, []))
    check("literal wildcards", search("%_") == (200, []))
    check("invalid limit", search(code, limit=31)[0] == 400)
    check("unsupported market", search(code, market="OTHER")[0] == 400)
    check("unknown symbol", get("/symbols/" + missing)[0] == 404)
    print(len(results), "catalog checks passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--code", required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--initials", required=True)
    parser.add_argument("--missing", default="ZZZZZZ")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    for symbol in (args.code, args.missing):
        if not (6 <= len(symbol) <= 9 and symbol.isascii() and symbol.isalnum()):
            parser.error("expected an ASCII catalog code")
    run(args.code, args.name, args.initials, args.missing, args.output)
