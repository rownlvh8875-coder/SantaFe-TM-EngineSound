"""Run the three application helpers against host-side fakes; does not launch Android."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('android19_jar',type=Path)
args = parser.parse_args()
api = str(args.android19_jar.resolve())
root = Path(__file__).resolve().parent
sources = sorted([*root.joinpath('java').rglob('*.java'), *root.joinpath('tests').rglob('*.java')])
with tempfile.TemporaryDirectory() as temp:
    subprocess.run(['java','com.sun.tools.javac.Main','-source','8','-target','8','-Xlint:-options','-cp',api,'-d',temp,*map(str,sources)],check=True)
    for cls in ('audio.TmEffectBusTest', 'audio.TmPcmMeterTest', 'vehicle.RawEngSpeedTest'):
        subprocess.run(['java','-cp',temp+os.pathsep+api,'com.easd.app.'+cls],check=True)
