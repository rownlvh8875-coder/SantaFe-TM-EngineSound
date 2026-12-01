"""Run the helper tests with minimal Android stubs. Python 3.10+ and a JDK are sufficient."""
from pathlib import Path
import subprocess
import tempfile


def main():
    root = Path(__file__).resolve().parent
    sources = sorted([*(root / 'java').rglob('*.java'), *(root / 'tests').rglob('*.java')])
    sources = [source for source in sources if source.name != 'ParkedAudio.java']
    with tempfile.TemporaryDirectory() as classes:
        subprocess.run(['java', 'com.sun.tools.javac.Main', '-source', '8', '-target', '8', '-Xlint:-options', '-encoding', 'UTF-8', '-d', classes, *sources], check=True)
        for helper in ('audio.TmEffectBusTest', 'audio.TmPcmMeterTest', 'vehicle.RawEngSpeedTest', 'diagnostic.TrialDataTest'):
            subprocess.run(['java', '-cp', classes, 'com.easd.app.' + helper], check=True)


if __name__ == '__main__':
    main()
