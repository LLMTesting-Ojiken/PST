"""Print Table 6 for one completed EET run. Python 3 standard library only."""
import gzip
import re
import sys
from pathlib import Path

path = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent / "data/eet_24h_20261207_123546.log.gz"
reader = gzip.open if path.suffix == ".gz" else open
segments = 0
final = {}
with reader(path, "rt", errors="replace") as stream:
    for line in stream:
        if line.startswith("===== SEGMENT"):
            segments += 1
        if line.startswith("=== Final Statistics ==="):
            final = {"complete": True}
        if final and ":" in line:
            key, value = line.split(":", 1)
            final[key.strip()] = value.strip()
if segments > 1 or "HIT CORE" not in final:
    sys.exit("Expected one completed run with a final coverage report.")
categories = ["JSON", "DATE_TIME", "MATH", "CORE", "AGGREGATE", "WINDOW"]
counts = [tuple(map(int, final[c].split("/"))) for c in categories]
hits, total = map(sum, zip(*counts))
seconds = float(final["Total time (seconds)"].split()[0])
queries = int(final["Total generated SQL"])
success = int(final["Executed successfully"])
if queries != success + int(final["Execution failed"]) or total != 132:
    sys.exit("Inconsistent totals.")
print("Seconds:", seconds, "SQL:", queries, "Successful:", success)
print("First attempts:", final["Ctor-phase generated"])
print("SQL/h:", round(queries * 3600 / seconds, 2), "Execution success:", final["Success rate"])
print("Method | Million SQL/h | First-attempt success | JSON | Date&Time | Math | Core | Agg | Win | Match rate")
print("EET", f"{queries * 3600 / seconds / 1e6:.2f}", final["Ctor-phase success rate"],
      *(f"{n}/{d}" for n, d in counts), f"{100 * hits / total:.2f}%", sep=" | ")
