#!/usr/bin/env python3
"""Sign only the isolated upgrade test package; never a distribution artifact."""
import importlib.util
from pathlib import Path
import re

path = Path(__file__).with_name('release.py')
spec = importlib.util.spec_from_file_location('release_tools', path)
tools = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tools)
source = tools.ROOT / 'upgradefixture/build/outputs/apk/debug/upgradefixture-debug.apk'
if not re.search(r"package: name='com\.vysp3r\.anthology\.test'", tools.run('aapt', 'dump', 'badging', source)):
    raise RuntimeError('Expected only the local instrumentation test package')
key = tools.SIGNING / 'release.p12'
password = tools.SIGNING / 'password'
if not key.is_file() or not password.is_file():
    raise RuntimeError('Existing signing material is required; it will not be created')
output = tools.NATIVE / '.build-cache/upgrade-fixture-tests.apk'
pending = output.with_suffix('.pending.apk')
aligned = output.with_suffix('.aligned.apk')
try:
    tools.run('zipalign', '-f', '-P', '16', '4', source, aligned)
    tools.run('apksigner', 'sign', '--ks', key, '--ks-key-alias', 'anthology', '--ks-pass', f'file:{password}', '--out', pending, aligned)
    if tools.certificates(pending) != [tools.CERTIFICATE.read_text().strip()]:
        raise RuntimeError('Test signer differs from the existing release')
    pending.replace(output)
finally:
    pending.unlink(missing_ok=True)
    aligned.unlink(missing_ok=True)
print('Signed isolated upgrade test APK; not a publishable application artifact')
