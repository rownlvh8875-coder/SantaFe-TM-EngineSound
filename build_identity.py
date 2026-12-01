"""Build the Android identity resources for the side-by-side 1.33.0 test package."""
import argparse
import hashlib
import struct
import zipfile
from pathlib import Path


PACKAGE = "kr.tm.easdlab"
LABEL = "e-ASD TM Lab"
VERSION = "1.33.0-tm.6"
VERSION_CODE = 13305
ORIGINAL_PACKAGE = "com.easd.app"
HASHES = {
    "AndroidManifest.xml": "0f652fbed4dd762dcb3dcaa6c3b698eaebfc1f02943a8c6525b538b85a45ba71",
    "resources.arsc": "fefe8d967a4b3d689d50358b7ddfac3c6fb8f7e5cfa5c4818f193846e967830c",
}
HEADER = struct.Struct("<HHI")
XML_START = 0x102
XML_END = 0x103


def chunks(data, start):
    while start < len(data):
        kind, size_header, size = HEADER.unpack_from(data, start)
        if size < size_header or size_header < 8 or start + size > len(data):
            raise ValueError("Malformed Android resource chunk")
        yield kind, bytearray(data[start:start + size])
        start += size


def string_pool(data):
    count, styles, flags, base, styles_offset = struct.unpack_from("<5I", data, 8)
    if styles or flags or styles_offset:
        raise ValueError("Expected the original UTF-16 manifest string pool")
    strings = []
    for index in range(count):
        position = base + struct.unpack_from("<I", data, 28 + index * 4)[0]
        size = struct.unpack_from("<H", data, position)[0]
        strings.append(data[position + 2:position + 2 + size * 2].decode("utf-16le"))
    return strings


def encode_pool(strings):
    data = bytearray()
    offsets = []
    for s in strings:
        entry = s.encode("utf-16le")
        offsets.append(len(data))
        data.extend(struct.pack("<H", len(entry) // 2) + entry + b"\0\0")
    data.extend(bytes(-len(data) % 4))
    base = 28 + 4 * len(strings)
    header = HEADER.pack(1, 28, base + len(data))
    fields = struct.pack("<5I", len(strings), 0, 0, base, 0)
    return header + fields + struct.pack(f"<{len(offsets)}I", *offsets) + data


def patch_manifest(xml):
    nodes = list(chunks(xml, 8))
    if nodes[0][0] != 1:
        raise ValueError("Missing XML string pool")
    before = string_pool(nodes[0][1])
    new_values = {
        ORIGINAL_PACKAGE: PACKAGE,
        "1.33.0": VERSION,
        ".ui.MainActivity": ORIGINAL_PACKAGE + ".ui.MainActivity",
        ".service.EngineSoundService": ORIGINAL_PACKAGE + ".service.EngineSoundService",
    }
    if not set(new_values) <= set(before):
        raise ValueError("Missing original manifest identities")
    after = [new_values.get(value, value) for value in before]
    label_id = len(after)
    after.append(LABEL)
    result = bytearray(encode_pool(after))
    removed = []
    labeled = []
    skipped = 0
    for kind, node in nodes[1:]:
        if skipped:
            skipped += int(kind == XML_START) - int(kind == XML_END)
            continue
        if kind == XML_START:
            tag = before[struct.unpack_from("<I", node, 20)[0]]
            start, stride, count = struct.unpack_from("<3H", node, 24)
            attrs = {}
            for i in range(count):
                pos = 16 + start + i * stride
                key = before[struct.unpack_from("<I", node, pos + 4)[0]]
                attrs[key] = pos
            if tag == "receiver" or tag == "uses-permission":
                value = struct.unpack_from("<I", node, attrs["name"] + 16)[0]
                if tag == "receiver" or before[value] == "android.permission.RECEIVE_BOOT_COMPLETED":
                    removed.append(before[value])
                    skipped = 1
                    continue
            if tag == "manifest":
                position = attrs["versionCode"] + 16
                if struct.unpack_from("<I", node, position)[0] != 13300:
                    raise ValueError("Unexpected original version code")
                struct.pack_into("<I", node, position, VERSION_CODE)
            if tag in ("application", "activity"):
                pos = attrs["label"]
                struct.pack_into("<I", node, pos + 8, label_id)
                struct.pack_into("<HBBI", node, pos + 12, 8, 0, 3, label_id)
                labeled.append(tag)
        result.extend(node)
    if skipped or removed != ["android.permission.RECEIVE_BOOT_COMPLETED", ".service.BootReceiver"]:
        raise ValueError("Unexpected boot registration layout")
    if labeled != ["application", "activity"]:
        raise ValueError("Launcher labeling failed")
    return HEADER.pack(3, 8, len(result) + 8) + result


def patch_resources(table):
    out = bytearray(table[:12])
    renamed = 0
    for kind, node in chunks(table, 12):
        if kind == 0x200:
            previous = node[12:268].decode("utf-16le").rstrip("\0")
            if previous != ORIGINAL_PACKAGE:
                raise ValueError("Wrong resource package")
            node[12:268] = PACKAGE.encode("utf-16le").ljust(256, b"\0")
            renamed += 1
        out.extend(node)
    if renamed != 1:
        raise ValueError("Expected one resource package")
    return bytes(out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original_apk", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    patches = {"AndroidManifest.xml": patch_manifest, "resources.arsc": patch_resources}
    result = {}
    with zipfile.ZipFile(args.original_apk) as apk:
        for name, function in patches.items():
            data = apk.read(name)
            if hashlib.sha256(data).hexdigest() != HASHES[name]:
                raise ValueError("Expected e-ASD 1.33.0 original " + name)
            result[name] = function(data)
    args.output.mkdir(parents=True, exist_ok=True)
    for name, data in result.items():
        (args.output / name).write_bytes(data)


if __name__ == "__main__":
    main()
