from hashlib import sha1
from io import BytesIO
import json
from pathlib import Path
import struct
import sys
import zipfile
import zlib

mod, known_dex = map(Path, sys.argv[1:])
with zipfile.ZipFile(mod) as package:
    expected = {
        "mod.json", "settings.json", "engine-audio.jar", "README.md", "LICENSE-HMG-API",
        "META-HMGAPI/manifest.json", "META-HMGAPI/signature",
    }
    assert sorted(package.namelist()) == sorted(expected)
    assert package.testzip() is None
    settings = json.loads(package.read("settings.json"))["settings"]
    mode = next(row for row in settings if row["key"] == "mode")
    assert mode["default"] == "off"
    with zipfile.ZipFile(BytesIO(package.read("engine-audio.jar"))) as jar:
        assert jar.namelist() == ["classes.dex"]
        dex = jar.read("classes.dex")
        assert dex == known_dex.read_bytes()
        assert dex[:8] == b"dex\n035\0"
        assert struct.unpack_from("<I", dex, 32)[0] == len(dex)
        assert sha1(dex[32:]).digest() == dex[12:32]
        assert zlib.adler32(dex[12:]) == struct.unpack_from("<I", dex, 8)[0]
print("PASS USB ZIP inventory, off default, API 19 DEX jar, no APK or installer scripts")
