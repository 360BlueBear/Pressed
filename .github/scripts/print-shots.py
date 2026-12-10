"""Prints each screenshot as base64 between markers, so it can be read from the log."""
import base64, pathlib, sys
for p in sorted(pathlib.Path(sys.argv[1]).glob("*.png")):
    print(f"=====SHOT {p.name} BEGIN=====")
    data = base64.b64encode(p.read_bytes()).decode()
    for i in range(0, len(data), 4000):
        print(data[i:i + 4000])
    print(f"=====SHOT {p.name} END=====")
