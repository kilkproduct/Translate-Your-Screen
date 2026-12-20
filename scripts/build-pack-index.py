#!/usr/bin/env python3
"""Build packs-index.json for a Marian pack release zip.

The index is consumed by PackManager.discover(); the `version` field must
equal the pack.json version the app synthesizes at install time, which is
MarianPack.deriveVersion(): SHA-256 over the ASCII SHA-256 digests of every
required file ordered by name, first 12 hex chars. MarianPackVersionTest
pins the shared test vector.

Usage:
    python3 scripts/build-pack-index.py <mt-xx-yy.zip> <packs-index.json>
"""
import hashlib
import json
import re
import sys
import zipfile

REQUIRED_FILES = [
    "config.json",
    "generation_config.json",
    "vocab.json",
    "source.spm",
    "target.spm",
    "encoder_model_int8.onnx",
    "decoder_model_int8.onnx",
    "decoder_with_past_model_int8.onnx",
]
PAIR_DIR = re.compile(r"^(zh|en|es)-(zh|en|es)$")


def sha256_of(zf: zipfile.ZipFile, name: str) -> str:
    digest = hashlib.sha256()
    with zf.open(name) as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main() -> None:
    zip_path, out_path = sys.argv[1], sys.argv[2]

    zip_digest = hashlib.sha256()
    with open(zip_path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            zip_digest.update(chunk)
    zip_sha = zip_digest.hexdigest()

    with zipfile.ZipFile(zip_path) as zf:
        names = [n for n in zf.namelist() if not n.endswith("/")]
        configs = [n for n in names if n.endswith("/config.json") or n == "config.json"]
        if len(configs) != 1:
            sys.exit(f"expected exactly one config.json, found {configs}")
        config_entry = configs[0]
        prefix = config_entry[: -len("config.json")]
        if "/" in prefix.rstrip("/"):
            sys.exit(f"model directory must sit at the archive root: {config_entry}")
        pair_dir = prefix.rstrip("/")
        if pair_dir:
            match = PAIR_DIR.match(pair_dir)
            if not match:
                sys.exit(f"cannot determine the language pair from directory '{pair_dir}'")
            source, target = match.group(1), match.group(2)
        else:
            # Root layout: the zip file name must carry the pair (mt-<src>-<tgt>.zip).
            stem = zip_path.rsplit("/", 1)[-1].rsplit(".", 1)[0]
            stem = stem[3:] if stem.startswith("mt-") else stem
            match = PAIR_DIR.match(stem)
            if not match:
                sys.exit(f"cannot determine the language pair from file name '{stem}'")
            source, target = match.group(1), match.group(2)

        digests = {}
        for required in REQUIRED_FILES:
            entry = prefix + required
            if entry not in names:
                sys.exit(f"archive is missing required file: {entry}")
            digests[required] = sha256_of(zf, entry)
        extras = set(names) - {prefix + r for r in REQUIRED_FILES}
        if extras:
            sys.exit(f"archive contains unexpected files: {sorted(extras)}")

    version_input = b"".join(
        digests[name].encode("ascii") for name in sorted(digests)
    )
    version = hashlib.sha256(version_input).hexdigest()[:12]

    pack_id = f"mt-{source}-{target}"
    index = {
        "packs": [
            {
                "id": pack_id,
                "source": source,
                "target": target,
                "version": version,
                "assetName": zip_path.rsplit("/", 1)[-1],
                "sha256": zip_sha,
                "bytes": __import__("os").path.getsize(zip_path),
            }
        ]
    }
    with open(out_path, "w", encoding="utf-8") as fh:
        json.dump(index, fh, indent=2, sort_keys=True)
        fh.write("\n")
    print(json.dumps(index, sort_keys=True))


if __name__ == "__main__":
    main()
