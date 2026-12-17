"""Reattach a public APK signature to its matching, zip-aligned build. No signing credentials required."""
import base64
import hashlib
import json
from pathlib import Path
import struct
import sys


def assemble(receipt_path, unsigned_path, output_path):
    proof = json.loads(Path(receipt_path).read_text())
    raw = Path(unsigned_path).read_bytes()
    if hashlib.sha256(raw).hexdigest() != proof["unsigned_sha256"]:
        raise ValueError("The unsigned APK does not match this build")
    if raw[-22:-18] != b'PK\x05\x06' or raw[-2:] != bytes(2):
        raise ValueError("Unexpected ZIP layout")
    offset = struct.unpack("<I", raw[-6:-2])[0]
    block = base64.b64decode(proof["apk_signature_block"], validate=True)
    if not block.endswith(b"APK Sig Block 42") or len(block) > 12000 or raw[offset:offset+4] != b"PK\x01\x02":
        raise ValueError("Unexpected APK signature or directory")
    signed = raw[:offset] + block + raw[offset:-6] + struct.pack("<I", offset + len(block)) + raw[-2:]
    if hashlib.sha256(signed).hexdigest() != proof["apk_sha256"]:
        raise ValueError("The released APK would differ from the verified package")
    Path(output_path).write_bytes(signed)


if __name__ == "__main__":
    assemble(*sys.argv[1:])
