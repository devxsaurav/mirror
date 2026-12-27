"""Extract machine-readable microsecond samples and compare medians."""
import argparse
import collections
import csv
from pathlib import Path
from statistics import median

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("logs", nargs="+", type=Path)
parser.add_argument("--output", type=Path, default=Path(__file__).with_name("samples.csv"))
args = parser.parse_args()

rows = collections.defaultdict(lambda: collections.defaultdict(dict))
for filename in args.logs:
    for line in filename.read_text().splitlines():
        if "trial," not in line:
            continue
        label, trial, arm, us = line.split("trial,", 1)[1].split(",")
        assert trial not in rows[label][arm]
        rows[label][arm][trial] = int(us)

if not rows or any(len(arms) != 2 or any(set(v) != set("1234567") for v in arms.values())
                   for arms in rows.values()):
    parser.error("expected complete seven-pair experiments")

with args.output.open("w") as output:
    writer = csv.writer(output, lineterminator="\n")
    writer.writerow(["experiment", "pair", "baseline_us", "candidate_us"])
    for label, arms in rows.items():
        a, b = sorted(arms)
        for trial in sorted(arms[a]):
            writer.writerow([label, trial, arms[a][trial], arms[b][trial]])
        baseline, candidate = [median(arms[arm].values()) / 1000 for arm in (a,b)]
        wins = sum(arms[a][t] > arms[b][t] for t in arms[a])
        print(f"{label:20} {baseline:9.3f} {candidate:9.3f} {100*(1-candidate/baseline):6.2f}% {baseline/candidate:.3f}x {wins}/7")
