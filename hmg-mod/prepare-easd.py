"""Create a byte-identical audio pack and isolate e-ASD's audio-only DEX classes."""
from hashlib import sha256
from pathlib import Path
import re
import sys
from zipfile import ZipFile, ZIP_DEFLATED

apk, disassembly, destination, pack = map(Path, sys.argv[1:])
expected = 'dd5c6b22fff91e4e8433e0b3709038e80490f00a91fe613c5ea9e523a75dfa6f'
with apk.open('rb') as original:
    assert sha256(original.read()).hexdigest() == expected, 'Unexpected e-ASD 1.24.0 APK'

with ZipFile(apk) as original, ZipFile(pack, 'w', ZIP_DEFLATED, compresslevel=3) as output:
    paths = sorted(n for n in original.namelist() if re.fullmatch(
        r'assets/(?:[a-z0-9_]+/)?(?:[a-z0-9_]+\.pcm|index\.txt)', n))
    assert sum(n.endswith('.pcm') for n in paths) == 561
    assert sum(n.endswith('/index.txt') for n in paths) == 11
    for name in paths:
        output.writestr(name, original.read(name))
with ZipFile(apk) as original, ZipFile(pack) as output:
    assert output.testzip() is None and output.namelist() == paths
    assert all(original.read(n) == output.read(n) for n in paths)
print('PASS 561 PCM files and 11 indexes copied byte-for-byte from e-ASD 1.24.0')

stock = disassembly / 'com/easd/app'
files = [
    'synth/MultiLoadVoice', 'synth/MultiLoadVoice$Layer', 'synth/MultiLoadVoice$Shot',
    'synth/SampleVoice', 'synth/SampleVoice$Loop', 'synth/ThrottleVoice', 'synth/EngineVoice', 'synth/VoiceMix',
    'audio/LoopBank', 'audio/Tone', 'audio/Shaper', 'audio/OutputStage',
    'model/ShiftMap', 'model/CarSpec', 'model/Transmission', 'model/Gearbox', 'model/Inputs',
    'model/ModeLink', 'model/FuelCut', 'L',
]
namespace = 'kr/tm/enginesound/easd'
for item in files:
    data = (stock / (item + '.smali')).read_text()
    data = data.replace('Lcom/easd/app/', 'L' + namespace + '/')
    if item in {'synth/MultiLoadVoice', 'audio/LoopBank'}:
        data = data.replace('Landroid/content/Context;', 'Lkr/tm/enginesound/EasdAssets;')
        data = data.replace('Landroid/content/res/AssetManager;', 'Lkr/tm/enginesound/EasdAssets;')
    if item == 'synth/MultiLoadVoice':
        for name, body in {
            'loadFxPrefs': '    return-void',
            'setBackfire': f'    sput-boolean p1, L{namespace}/synth/MultiLoadVoice;->backfireOn:Z\n    return-void',
            'setBov': f'    sput-boolean p1, L{namespace}/synth/MultiLoadVoice;->bovOn:Z\n    return-void',
        }.items():
            data, count = re.subn(
                rf'(\.method public static {name}\([^\n]+\n).*?\n\.end method',
                lambda match: match[1] + '    .locals 0\n' + body + '\n.end method',
                data, flags=re.S,
            )
            assert count == 1, name
    path = destination / namespace / (item + '.smali')
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(data)
print('PASS isolated 20 audio/model classes; redirected asset reads and three preference methods')
