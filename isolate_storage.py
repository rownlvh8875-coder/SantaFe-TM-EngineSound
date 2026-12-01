"""Give e-ASD TM Lab separate optional USB output and visible UI identity."""
import argparse
from pathlib import Path


CHANGES = {
    "Settings.smali": [
        ("e-asd_settings.txt", "e-asd_tm_lab_settings.txt", 4),
        (".easd_probe", ".easd_tm_lab_probe", 1),
        ("# e-ASD 1.33.0 settings", "# e-ASD TM Lab settings", 1),
    ],
    "vehicle/PaddleLog.smali": [('"e-ASD"', '"e-ASD-TM-Lab"', 1)],
    "vehicle/SignalScan.smali": [('"e-ASD"', '"e-ASD-TM-Lab"', 1)],
    "ui/TestPage.smali": [
        ('"e-ASD"', '"e-ASD-TM-Lab"', 1), ("e-ASD/tests", "e-ASD-TM-Lab/tests", 1)
    ],
    "service/EngineSoundService.smali": [('"e-ASD"', '"e-ASD TM Lab"', 2)],
    "ui/MainActivity.smali": [('"e-ASD 1.33.0"', '"e-ASD TM Lab 1.33.0-tm.6"', 1)],
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("smali", type=Path)
    args = parser.parse_args()
    texts = {}
    for name, changes in CHANGES.items():
        target = args.smali / "com/easd/app" / name
        text = target.read_text()
        for old, new, count in changes:
            if text.count(old) != count:
                raise ValueError("Expected e-ASD 1.33.0 literal in " + name + ": " + old)
            text = text.replace(old, new)
        texts[target] = text
    for target, text in texts.items():
        target.write_text(text)


if __name__ == "__main__":
    main()
