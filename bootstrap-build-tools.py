#!/usr/bin/env python3
"""Download pinned build tools from official sources; verify before extraction."""
from pathlib import Path, PurePosixPath
import hashlib
import json
import os
import re
import stat
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

TOOLS = Path(os.environ.get('OPENWORKBENCH_TOOLCHAINS', Path(__file__).resolve().parent / '.toolchains')).expanduser().resolve()
TOOLS.mkdir(parents=True, exist_ok=True)
GRADLE_VERSION = '8.11.1'
REPOSITORY_URL = 'https://dl.google.com/android/repository/repository2-1.xml'

def request(url):
    if not url.startswith('https://'):
        raise ValueError('HTTPS required')
    return urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent': 'OpenWorkbench-build-bootstrap/0.1'}), timeout=90)

def read_small(url, limit=16_000_000):
    with request(url) as response:
        data = response.read(limit + 1)
        if len(data) > limit:
            raise ValueError('Metadata response exceeded limit')
        return data

def download(url, target, algorithm, expected):
    if target.exists():
        digest = hashlib.new(algorithm, target.read_bytes()).hexdigest()
        if digest == expected:
            print('Verified cached:', target.name, flush=True)
            return
        raise ValueError('Existing download does not match checksum: ' + str(target))
    size = 0
    with request(url) as response, target.open('xb') as output:
        digest = hashlib.new(algorithm)
        while True:
            chunk = response.read(1024 * 1024)
            if not chunk:
                break
            size += len(chunk)
            if size > 600_000_000:
                raise ValueError('Download too large')
            output.write(chunk)
            digest.update(chunk)
            if size % (20 * 1024 * 1024) == 0:
                print(target.name, size // (1024 * 1024), 'MiB', flush=True)
    if digest.hexdigest() != expected:
        raise ValueError('Checksum mismatch; file retained for investigation: ' + str(target))
    print('Verified download:', target.name, size, 'bytes', flush=True)

def extract(archive, root, strip_prefix=''):
    root = root.resolve()
    if TOOLS not in root.parents and root != TOOLS:
        raise ValueError('Extraction outside build tools')
    root.mkdir(parents=True, exist_ok=True)
    total = 0
    with zipfile.ZipFile(archive) as z:
        for entry in z.infolist():
            name = entry.filename
            if strip_prefix:
                if not name.startswith(strip_prefix):
                    raise ValueError('Unexpected archive layout')
                name = name[len(strip_prefix):]
            if not name:
                continue
            rel = PurePosixPath(name)
            if rel.is_absolute() or '..' in rel.parts or '\\' in name:
                raise ValueError('Unsafe archive path')
            mode = entry.external_attr >> 16
            if stat.S_ISLNK(mode):
                raise ValueError('Archive symlink rejected')
            total += entry.file_size
            if total > 1_000_000_000:
                raise ValueError('Expanded archive too large')
            dest = root.joinpath(*rel.parts)
            if root not in dest.resolve().parents:
                raise ValueError('Extraction path escaped')
            if entry.is_dir():
                dest.mkdir(parents=True, exist_ok=True)
            else:
                dest.parent.mkdir(parents=True, exist_ok=True)
                with z.open(entry) as source, dest.open('wb') as output:
                    while chunk := source.read(1024 * 1024):
                        output.write(chunk)
                if mode & 0o111:
                    dest.chmod(0o755)

def local_name(tag):
    return tag.rsplit('}', 1)[-1]

gradle_url = f'https://downloads.gradle.org/distributions/gradle-{GRADLE_VERSION}-bin.zip'
gradle_sha = read_small(gradle_url + '.sha256', 1024).decode().strip().split()[0]
if not re.fullmatch('[0-9a-f]{64}', gradle_sha):
    raise ValueError('Invalid Gradle checksum')
gradle_zip = TOOLS / f'gradle-{GRADLE_VERSION}-bin.zip'
gradle_download_url = os.environ.get('OPENWORKBENCH_GRADLE_MIRROR', gradle_url)
download(gradle_download_url, gradle_zip, 'sha256', gradle_sha)
extract(gradle_zip, TOOLS)
print('Gradle prepared:', TOOLS / f'gradle-{GRADLE_VERSION}', flush=True)

repo = ET.fromstring(read_small(REPOSITORY_URL))
package = next((p for p in repo.iter() if local_name(p.tag) == 'remotePackage' and p.attrib.get('path') == 'cmdline-tools;12.0'), None)
if package is None:
    raise ValueError('Pinned Android command-line tools 12.0 not present in official metadata')
selected = None
for archive in package.iter():
    if local_name(archive.tag) != 'archive':
        continue
    fields = {local_name(n.tag): (n.text or '').strip() for n in archive.iter()}
    if fields.get('host-os') == 'linux':
        selected = fields
        break
if not selected:
    raise ValueError('Linux SDK archive missing')
relative_url = selected['url']
if '/' in relative_url or '..' in relative_url:
    raise ValueError('Unexpected SDK URL')
checksum = selected['checksum']
if not re.fullmatch('[0-9a-fA-F]{40}', checksum):
    raise ValueError('Expected SDK SHA-1 checksum from official metadata')
sdk_url = 'https://dl.google.com/android/repository/' + relative_url
sdk_zip = TOOLS / relative_url
download(sdk_url, sdk_zip, 'sha1', checksum.lower())
sdk_root = TOOLS / 'android-sdk'
extract(sdk_zip, sdk_root / 'cmdline-tools' / '12.0', 'cmdline-tools/')
manifest = {'gradleVersion': GRADLE_VERSION, 'gradleUrl': gradle_url, 'gradleDownloadUrl': gradle_download_url, 'gradleSha256': gradle_sha, 'sdkCliVersion': '12.0', 'sdkCliUrl': sdk_url, 'sdkCliSha1': checksum, 'sdkRoot': str(sdk_root)}
(TOOLS / 'verified-build-tools.json').write_text(json.dumps(manifest, indent=2) + '\n')
print('Android CLI prepared:', sdk_root, flush=True)
