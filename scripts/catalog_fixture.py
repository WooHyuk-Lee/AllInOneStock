"""Create a new operator-local synthetic catalog for offline PAPER search checks."""
import argparse
from pathlib import Path
import zipfile


def make_record(market, index):
    number = index + (30000 if market == "kosdaq" else 0)
    code, name = str(700000 + number), "테스트 Alpha " + str(number)
    if market == "kospi" and index < 3:
        code, name = [("005930", "가상 기준"), ("000660", "가상 검색"), ("700002", "Omega Alpha")][index]
    isin = f"KR7{number:08d}{number % 10}"
    length, spac, preferred = (227, 29, 158) if market == "kospi" else (221, 24, 153)
    tail = bytearray(b" " * length)
    tail[:2] = {4: b"EF", 5: b"EN", 6: b"ZZ"}.get(index, b"ST")
    tail[spac] = ord("Y" if index == 7 else "N")
    tail[preferred] = ord("2" if index == 3 else "0")
    return code.encode("ascii").ljust(9) + isin.encode("ascii") + name.encode("cp949").ljust(40) + tail


def generate(directory, per_market):
    if not 500 <= per_market <= 20000:
        raise ValueError("Use 500 to 20000 synthetic records per market")
    directory.mkdir(parents=True, exist_ok=False)
    for market in ("kospi", "kosdaq"):
        entry = market + "_code.mst"
        with zipfile.ZipFile(directory / (entry + ".zip"), "x", zipfile.ZIP_DEFLATED) as archive:
            with archive.open(entry, "w") as stream:
                for index in range(per_market):
                    stream.write(make_record(market, index) + b"\r\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("new_directory", type=Path)
    parser.add_argument("--per-market", type=int, default=600)
    args = parser.parse_args()
    generate(args.new_directory, args.per_market)
