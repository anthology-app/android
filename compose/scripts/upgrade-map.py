#!/usr/bin/env python3
"""Export only fixture-call symbols after matching an APK's embedded R8 map ID."""
import base64
import json
from pathlib import Path
import re
import sys
import zipfile

apk, mapping, output = map(Path, sys.argv[1:])
text = mapping.read_text()
identifier = re.search(r'^# pg_map_id: (\w+)', text, re.M).group(1)
with zipfile.ZipFile(apk) as archive:
    ids = set()
    for name in archive.namelist():
        if re.fullmatch(r'classes[0-9]*\.dex', name):
            ids.update(value.decode() for value in re.findall(rb'"pg-map-id":"([^"]+)"', archive.read(name)))
if identifier not in ids:
    raise RuntimeError('Mapping is not the one embedded in this APK')
result = {'mapId': identifier}
for short, methods in {'NativeSecurity': ['encrypt', 'decrypt', 'saveGrant', 'localOwner'],
                       'OfflineUnlock': ['remember', 'restore'], 'ManagedMediaStore': ['operation']}.items():
    match = re.search(r'^com\.vysp3r\.anthology\.' + short + r' -> ([^:]+):\n(.*?)(?=^[^\s#].* -> .*:$|\Z)', text, re.M | re.S)
    if not match:
        raise RuntimeError(f'Missing fixture class {short}')
    record = {'class': match[1]}
    for method in methods:
        names = sorted(set(re.findall(r'(?<![\w.])' + method + r'\([^\n]*? -> ([\w$]+)', match[2])))
        if not names:
            raise RuntimeError(f'Missing fixture method {short}.{method}')
        record[method] = names
    result[short] = record
output.write_text(base64.b64encode(json.dumps(result).encode()).decode() + '\n')
print('Validated fixture symbols against embedded APK mapping ID ' + identifier)
