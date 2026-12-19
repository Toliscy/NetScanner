"""
Φτιάχνει το app/src/main/assets/oui.txt: "AABBCC<TAB>Κατασκευαστής" για κάθε μπλοκ MAC.
Δέχεται είτε το αρχείο "manuf" του Wireshark είτε το oui.csv της IEEE.
Χρήση: python3 make_oui.py <είσοδος> <έξοδος>
"""
import csv
import re
import sys

SUFFIX = re.compile(
    r"[\s,.]+(inc|incorporated|ltd|limited|llc|l\.l\.c|co|corp|corporation|company|gmbh|ag|sa|s\.a|"
    r"srl|s\.r\.l|bv|b\.v|nv|oy|ab|as|a/s|spa|s\.p\.a|kg|pte|pty|plc|kk|k\.k)\.?$",
    re.IGNORECASE,
)


def clean(name: str) -> str:
    name = " ".join(name.replace('"', "").split())
    prev = None
    while prev != name:                      # αφαιρεί διαδοχικές καταλήξεις ("Co., Ltd.")
        prev = name
        name = SUFFIX.sub("", name).strip(" ,.")
    return name[:40] or prev[:40]


def from_manuf(lines):
    for line in lines:
        if not line.strip() or line.startswith("#"):
            continue
        parts = line.rstrip("\n").split("\t")
        if len(parts) < 2:
            continue
        prefix = parts[0].strip()
        if "/" in prefix:                    # μικρότερα μπλοκ (MA-M/MA-S): τα αγνοούμε
            continue
        hexed = re.sub(r"[^0-9A-Fa-f]", "", prefix)
        if len(hexed) != 6:
            continue
        name = parts[2] if len(parts) > 2 and parts[2].strip() else parts[1]
        yield hexed.upper(), clean(name)


def from_ieee_csv(text):
    for row in csv.DictReader(text.splitlines()):
        if row.get("Registry") != "MA-L":
            continue
        yield row["Assignment"].upper(), clean(row["Organization Name"])


def main(src, dst):
    text = open(src, encoding="utf-8", errors="replace").read()
    rows = from_ieee_csv(text) if text.startswith("Registry,") else from_manuf(text.splitlines())
    out = {}
    for oui, name in rows:
        if name:
            out.setdefault(oui, name)
    with open(dst, "w", encoding="utf-8") as f:
        for oui in sorted(out):
            f.write(f"{oui}\t{out[oui]}\n")
    print(f"{len(out)} κατασκευαστές -> {dst}")
    if len(out) < 1000:
        sys.exit("Πολύ λίγες εγγραφές· κάτι πήγε στραβά")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
