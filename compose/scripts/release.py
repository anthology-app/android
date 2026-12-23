#!/usr/bin/env python3
"""Sign and verify Anthology releases; never touch Glasshaven keys/APKs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import struct
import zipfile

ROOT = Path(__file__).resolve().parents[1]
NATIVE = ROOT.parent
PACKAGE = 'com.vysp3r.anthology'
SIGNING = Path(os.environ.get('ANTHOLOGY_SIGNING_DIR', str(NATIVE / '.build-cache/signing/anthology')))
CERTIFICATE = ROOT / 'release-signing.sha256'
TOOLS = Path(os.environ.get('ANDROID_HOME', '/opt/android-sdk')) / 'build-tools/37.0.0'


def run(name, *args):
    result = subprocess.run([str(TOOLS / name), *map(str, args)], capture_output=True, text=True)
    if result.returncode:
        raise RuntimeError(f'{name} failed; signing material and existing release were retained')
    return result.stdout


def inspect(apk):
    output = run('aapt', 'dump', 'badging', apk)
    if 'application-debuggable' in output:
        raise RuntimeError('A debuggable APK cannot be a release artifact')
    match = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", output)
    if not match or match[1] != PACKAGE or "application-label:'Anthology'" not in output:
        raise RuntimeError('Unexpected application identity')
    return {'applicationId': PACKAGE, 'versionCode': int(match[2]), 'version': match[3]}


def certificates(apk):
    output = run('apksigner', 'verify', '--verbose', '--print-certs', apk)
    # Build-Tools 37 labels signers by signature scheme; earlier versions use
    # ordinal signer numbers. A certificate can appear for multiple schemes.
    values = re.findall(
        r'^(?:Signer #\d+|V[1-4](?:\.\d+)? Signer(?: #\d+)?):? certificate SHA-256 digest: ([a-fA-F0-9]{64})\s*$',
        output, re.M)
    if not values:
        raise RuntimeError('No verified APK signer')
    return sorted({value.lower() for value in values})


def digest(apk):
    with apk.open('rb') as source:
        value = hashlib.sha256()
        for block in iter(lambda: source.read(1024 * 1024), b''):
            value.update(block)
        return value.hexdigest()


def verify_elf_alignment(data, abi):
    """Validate the APK ABI and its actual ELF LOAD alignment before signing."""
    if len(data) < 20 or data[:4] != b'\x7fELF' or data[5] != 1 or data[4] not in (1, 2):
        raise RuntimeError('Unsupported native ELF header')
    expected = {'arm64-v8a': (2, 183), 'armeabi-v7a': (1, 40), 'x86_64': (2, 62)}
    if abi not in expected or (data[4], struct.unpack_from('<H', data, 18)[0]) != expected[abi]:
        raise RuntimeError('Native ELF class or machine differs from its APK ABI')
    wide = data[4] == 2
    if len(data) < (64 if wide else 52):
        raise RuntimeError('Truncated native ELF header')
    # Android's 16 KiB requirement applies to 64-bit ABIs. ARMv7 uses 4 KiB
    # pages; retain that ABI without rejecting compatible prebuilt libraries.
    required_alignment = 16384 if wide else 4096
    offset = struct.unpack_from('<Q' if wide else '<I', data, 32 if wide else 28)[0]
    stride, count = struct.unpack_from('<HH', data, 54 if wide else 42)
    required = 56 if wide else 32
    if stride < required or count > 256 or offset + stride * count > len(data):
        raise RuntimeError('Invalid native ELF program headers')
    loads = 0
    for index in range(count):
        row = offset + index * stride
        if struct.unpack_from('<I', data, row)[0] != 1:
            continue
        loads += 1
        file_offset, virtual = struct.unpack_from('<QQ' if wide else '<II', data, row + (8 if wide else 4))
        alignment = struct.unpack_from('<Q' if wide else '<I', data, row + (48 if wide else 28))[0]
        if alignment < required_alignment or alignment & (alignment - 1) or file_offset % alignment != virtual % alignment:
            raise RuntimeError('Native ELF LOAD alignment is incompatible with its APK ABI')
    if not loads:
        raise RuntimeError('Native ELF has no LOAD segment')


def validate(apk, previous=None):
    metadata = inspect(apk)
    if not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+', metadata['version']):
        raise RuntimeError('Release version names must use numeric major.minor.patch')
    signers = certificates(apk)
    if signers != [CERTIFICATE.read_text().strip()]:
        raise RuntimeError('APK signer differs from the pinned Anthology certificate')
    if previous:
        prior = inspect(previous)
        if metadata['versionCode'] <= prior['versionCode']:
            raise RuntimeError('Replacement must increase versionCode')
        if tuple(map(int, metadata['version'].split('.'))) <= tuple(map(int, prior['version'].split('.'))):
            raise RuntimeError('Replacement must increase versionName')
        if signers != certificates(previous):
            raise RuntimeError('Replacement signing identity differs from the previous Anthology release')
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        for abi in ('arm64-v8a', 'armeabi-v7a', 'x86_64'):
            if f'lib/{abi}/libglasshaven_argon2.so' not in names:
                raise RuntimeError(f'Missing native Argon2 ABI {abi}')
        for name in names:
            if name.startswith('lib/') and name.endswith('.so'):
                verify_elf_alignment(archive.read(name), name.split('/')[1])
        if any('tauri' in name.lower() for name in names):
            raise RuntimeError('Unexpected Tauri runtime artifact')
    run('zipalign', '-c', '-P', '16', '-v', '4', apk)
    return {**metadata, 'size': apk.stat().st_size, 'sha256': digest(apk), 'certificateSha256': signers[0]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=('sign', 'verify'))
    parser.add_argument('--apk', type=Path)
    parser.add_argument('--previous', type=Path, help='Previous Anthology APK, never the retired Glasshaven APK')
    args = parser.parse_args()
    if args.operation == 'sign':
        key = SIGNING / 'release.p12'
        password = SIGNING / 'password'
        if not key.is_file() or not password.is_file():
            raise RuntimeError('Restore the existing private signing material; key generation is intentionally unavailable')
        source = args.apk or ROOT / 'app/build/outputs/apk/release/app-release-unsigned.apk'
        metadata = inspect(source)
        config = (ROOT / 'app/build.gradle.kts').read_text()
        if f'versionCode = {metadata["versionCode"]}' not in config or f'versionName = "{metadata["version"]}"' not in config:
            raise RuntimeError('APK metadata differs from tracked standalone Gradle source')
        output = NATIVE / 'artifacts' / f'anthology-{metadata["version"]}-android.apk'
        output.parent.mkdir(exist_ok=True)
        pending = output.with_suffix('.pending.apk')
        aligned = output.with_suffix('.aligned.apk')
        try:
            run('zipalign', '-f', '-P', '16', '4', source, aligned)
            run('apksigner', 'sign', '--ks', key, '--ks-key-alias', 'anthology', '--ks-pass', f'file:{password}', '--out', pending, aligned)
            metadata = validate(pending, args.previous)
            mapping = ROOT / 'app/build/outputs/mapping/release/mapping.txt'
            mapping_text = mapping.read_text()
            map_id = re.search(r'^# pg_map_id: (\w+)', mapping_text, re.M)
            with zipfile.ZipFile(pending) as archive:
                embedded = set()
                for name in archive.namelist():
                    if re.fullmatch(r'classes[0-9]*\.dex', name):
                        embedded.update(value.decode() for value in re.findall(rb'"pg-map-id":"([^"]+)"', archive.read(name)))
            if not map_id or map_id[1] not in embedded:
                raise RuntimeError('Release mapping does not match the candidate APK')
            pending.replace(output)
            output.with_suffix('.mapping.txt').write_text(mapping_text)
            output.with_suffix('.apk.sha256').write_text(f'{metadata["sha256"]}  {output.name}\n')
            output.with_suffix('.apk.json').write_text(json.dumps(metadata) + '\n')
        finally:
            pending.unlink(missing_ok=True)
            aligned.unlink(missing_ok=True)
        print(f'Signed and verified {output.name}; distribution unchanged')
    else:
        if not args.apk:
            parser.error('verify requires --apk pointing to the signed artifact')
        metadata = validate(args.apk, args.previous)
        recorded = json.loads(args.apk.with_suffix('.apk.json').read_text())
        if recorded != metadata:
            raise RuntimeError('Recorded release metadata differs from verified artifact')
        print(f'Verified Anthology {metadata["version"]} / {metadata["versionCode"]}')


if __name__ == '__main__':
    main()
