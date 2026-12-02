"""Creates the scanner channels of the neutral scan (data/scan/neutral) as an own approximation.

Narrow-band Gaussian curves, no datasheet and no measurement. Replace only with own measured values in the same format
(AGENTS.md "Licenses and Sources"). The film data is produced by tools/build_film.py.
"""

from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent
WL = np.arange(380.0, 781.0, 5.0)
HEADER = (
    "# Eigene Näherung – synthetisch erzeugt von tools/make_scan_channels.py, NICHT aus einem Datenblatt.\n"
    "# Ersetzen nur durch eigene Messwerte im selben Format."
)


def gauss(wl, peak, sigma):
    return np.exp(-0.5 * ((wl - peak) / sigma) ** 2)


def write(path: Path, columns: str, x, y, note: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    lines = [HEADER, f"# {note}", columns] + [f"{a:.6g},{b:.6g}" for a, b in zip(x, y)]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> None:
    scan = ROOT / "data/scan/neutral"
    channels = {"red": gauss(WL, 655, 12), "green": gauss(WL, 540, 15), "blue": gauss(WL, 445, 15)}
    for k, c in channels.items():
        write(scan / f"channel_{k}.csv", "wavelength_nm,relative_response", WL, c,
              f"Scannerkanal {k} (Licht × Sensor), Schmalband-Näherung")
    print("Scanner channels written to", scan)


if __name__ == "__main__":
    main()
