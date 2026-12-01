"""Rebuild the unsigned TM Lab application from the exact e-ASD 1.33.0 APK."""
import argparse
import hashlib
import shutil
import struct
import sys
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile, ZipInfo

from build_identity import patch_manifest, patch_resources

ORIGINAL = 'fa228bd49b689c160c1e37f8a3b125f8e4ee416a0aae4a53fbd06932110259be'
BAK = 'com.android.tools.smali.baksmali.Main'
SMALI = 'com.android.tools.smali.smali.Main'
SIG = {'META-INF/MANIFEST.MF', 'META-INF/MOD.SF', 'META-INF/MOD.RSA'}


def package(original, destination, dex):
    with ZipFile(original) as src, ZipFile(destination, 'x') as dst:
        if src.testzip() or len(set(src.namelist())) != len(src.infolist()):
            raise ValueError('Invalid original ZIP contents')
        changes = {
            'classes.dex': dex.read_bytes(),
            'AndroidManifest.xml': patch_manifest(src.read('AndroidManifest.xml')),
            'resources.arsc': patch_resources(src.read('resources.arsc')),
        }
        for old in src.infolist():
            name = old.filename
            if name in SIG:
                continue
            entry = ZipInfo(name, old.date_time)
            entry.compress_type = old.compress_type
            entry.external_attr = old.external_attr
            if entry.compress_type == ZIP_STORED:
                # APK assets opened with a file descriptor need aligned stored entries.
                start = dst.fp.tell() + 30 + len(name.encode('utf-8'))
                pad = -start % 4
                if pad:
                    entry.extra = struct.pack('<HH', 0xffff, pad) + bytes(pad)
            data = changes[name] if name in changes else src.read(old)
            dst.writestr(entry, data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('original_apk', type=Path)
    parser.add_argument('jadx_all_jar', type=Path, help='jadx-1.5.5-all.jar from the JADX distribution')
    parser.add_argument('unsigned_output', type=Path)
    args = parser.parse_args()
    original = args.original_apk.resolve()
    if hashlib.sha256(original.read_bytes()).hexdigest() != ORIGINAL:
        raise SystemExit('This patch requires the original e-ASD 1.33.0 APK.')
    if args.unsigned_output.exists():
        raise SystemExit('Output already exists.')
    root = Path(__file__).resolve().parent
    java = ['java', '-XX:ActiveProcessorCount=1', '-cp', str(args.jadx_all_jar.resolve())]
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        with ZipFile(original) as apk:
            (work / 'classes.dex').write_bytes(apk.read('classes.dex'))
        original_tree = work / 'original-smali'
        tree = work / 'smali'
        subprocess.run(java + [BAK, 'disassemble', '--api', '19', '-o', str(original_tree), str(work / 'classes.dex')], check=True)
        shutil.copytree(original_tree, tree)
        subprocess.run(['patch', '--batch', '--fuzz=0', '-p1', '-i', str(root / 'engine-audio-shift.patch')], cwd=tree, check=True)
        subprocess.run([sys.executable, str(root / 'isolate_storage.py'), str(tree)], check=True)
        dex = work / 'lab.dex'
        subprocess.run(java + [SMALI, 'assemble', '--api', '19', '-o', str(dex), str(tree)], check=True)
        expected = (root / 'classes.dex.sha256').read_text().strip()
        if hashlib.sha256(dex.read_bytes()).hexdigest() != expected:
            raise SystemExit('Unexpected assembled DEX hash.')
        assembled_tree = work / 'assembled-smali'
        subprocess.run(java + [BAK, 'disassemble', '--api', '19', '-o', str(assembled_tree), str(dex)], check=True)
        tests = root / 'tests'
        subprocess.run([sys.executable, str(tests / 'verify_ui.py'), assembled_tree], check=True)
        for script in ('verify_shift.py', 'link_check.py'):
            subprocess.run([sys.executable, str(tests / script), original_tree, assembled_tree], check=True)
        artifact = work / 'unsigned.apk'
        package(original, artifact, dex)
        with artifact.open('rb') as source, args.unsigned_output.open('xb') as target:
            shutil.copyfileobj(source, target)


if __name__ == '__main__':
    main()
