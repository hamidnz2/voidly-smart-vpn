"""Build offline Android assets from sapics/ip-location-db server-country CSVs (PDDL)."""
from pathlib import Path
from ipaddress import ip_address
import sys, csv, hashlib, re

out = Path(__file__).resolve().parents[1] / "app/src/main/assets"
out.mkdir(exist_ok=True)
for version, width, source in [(4,4,sys.argv[1]), (6,16,sys.argv[2])]:
    prior = -1
    data = bytearray()
    with open(source, encoding="utf-8") as rows:
        for lo, hi, country in csv.reader(rows):
            l, h = ip_address(lo), ip_address(hi)
            assert l.version == h.version == version and prior < int(l) <= int(h)
            assert re.fullmatch("[A-Z]{2}", country)
            if int(l) > prior+1:
                data += (prior+1).to_bytes(width, "big") + b"--"
            data += l.packed + country.encode("ascii")
            prior = int(h)
    if prior + 1 < 1 << (width*8):
        data += (prior+1).to_bytes(width, "big") + b"--"
    assert len(data) > 10000
    (out / f"country{version}.bin").write_bytes(data)
    print(version, len(data), hashlib.sha256(data).hexdigest())
