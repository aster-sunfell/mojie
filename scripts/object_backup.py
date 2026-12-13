"""Read and restore the deployment's private bucket through its S3 endpoint."""
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import urllib.parse
import xml.etree.ElementTree as ET
import zipfile


@contextmanager
def local_backend_stopped(compose_file):
    # Local Java runs outside Compose. Reserve its port until maintenance ends.
    if Path(compose_file).resolve() != Path(__file__).resolve().parents[1] / 'deploy/compose.yaml':
        yield
        return
    try:
        guard = socket.create_server(('127.0.0.1', 8080))
    except OSError as error:
        raise RuntimeError('Stop the local backend and free 127.0.0.1:8080 before maintenance') from error
    with guard:
        yield


# Expand credentials inside the storage container. Only bucket-relative URLs from
# this module are passed as arguments, including percent-encoded object keys.
_CURL = '''path=$1
shift
exec curl --silent --show-error --fail --globoff \
  --aws-sigv4 aws:amz:us-east-1:s3 --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
  "http://127.0.0.1:8333/$S3_BUCKET/$path" "$@"'''


def request(compose, path, *args, **io):
    return subprocess.run([*compose, 'exec', '-T', 'seaweedfs', 'sh', '-c', _CURL,
                           's3', path, *args], check=True, **io)


def keys(compose):
    token = None
    while True:
        query = {'list-type': '2'}
        if token:
            query['continuation-token'] = token
        response = request(compose, '?' + urllib.parse.urlencode(query), stdout=subprocess.PIPE)
        root = ET.fromstring(response.stdout)
        yield from (entry.text for entry in root.findall('{*}Contents/{*}Key'))
        if root.findtext('{*}IsTruncated') != 'true':
            return
        token = root.findtext('{*}NextContinuationToken')
        if not token:
            raise ValueError('Missing S3 continuation token')


def url(key):
    if not key or any(part in ('.', '..') for part in key.split('/')):
        raise ValueError('Unsupported object key: ' + key)
    return urllib.parse.quote(key, safe='/')


def digest(stream):
    checksum = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b''):
        checksum.update(block)
    return checksum.hexdigest()


def snapshot(compose, path):
    objects = {}
    with zipfile.ZipFile(path, 'x', allowZip64=True) as archive:
        for key in keys(compose):
            with tempfile.TemporaryFile() as data:
                request(compose, url(key), stdout=data)
                size = data.tell()
                data.seek(0)
                objects[key] = {'size': size, 'sha256': digest(data)}
                data.seek(0)
                with archive.open(key, 'w', force_zip64=True) as entry:
                    shutil.copyfileobj(data, entry)
    return objects


def skill_manifest(compose, user='mojie', database='mojie'):
    query = """
        SELECT json_build_object(
            'versions', COALESCE((SELECT json_agg(v) FROM
                (SELECT id, skill_id, status, storage_key FROM tb_skill_version) v), '[]'),
            'files', COALESCE((SELECT json_agg(f) FROM
                (SELECT version_id, relative_path, hash, size_bytes, mime FROM tb_skill_file) f), '[]'))
        """
    result = subprocess.check_output([*compose, 'exec', '-T', 'postgres', 'psql', '-U', user,
                                     '-d', database, '-At', '-v', 'ON_ERROR_STOP=1', '-c', query])
    return json.loads(result)


def verify_references(manifest):
    ready = {v['id'] for v in manifest['versions'] if v['status'] == 'READY'}
    for f in manifest['files']:
        if f['version_id'] not in ready or f['mime'] == 'inode/directory':
            continue
        sha = f['hash'].strip()
        key = f"skills/packages/{f['version_id']}/{sha}"
        if manifest['objects'].get(key) != {'size': f['size_bytes'], 'sha256': sha}:
            raise ValueError('Missing or corrupt Skill object: ' + key)


def restore(compose, backup):
    manifest = json.loads((backup / 'manifest.json').read_text())
    verify_references(manifest)
    if next(keys(compose), None) is not None:
        raise ValueError('Restore requires an empty object bucket')
    with zipfile.ZipFile(backup / 'objects.zip') as archive:
        if sorted(archive.namelist()) != sorted(manifest['objects']):
            raise ValueError('Object archive does not match the manifest')
        for key, expected in manifest['objects'].items():
            with archive.open(key) as entry, tempfile.TemporaryFile() as data:
                shutil.copyfileobj(entry, data)
                size = data.tell()
                data.seek(0)
                if size != expected['size'] or digest(data) != expected['sha256']:
                    raise ValueError('Corrupt archived object: ' + key)
                data.seek(0)
                request(compose, url(key), '--upload-file', '-', stdin=data)


def verify(compose, backup):
    manifest = json.loads((backup / 'manifest.json').read_text())
    verify_references(manifest)
    restored = skill_manifest(compose)
    for field, order in [('versions', lambda row: row['id']),
                         ('files', lambda row: (row['version_id'], row['relative_path']))]:
        if sorted(restored[field], key=order) != sorted(manifest[field], key=order):
            raise ValueError('Restored database differs from backup: ' + field)
    for key, expected in manifest['objects'].items():
        with tempfile.TemporaryFile() as data:
            request(compose, url(key), stdout=data)
            size = data.tell()
            data.seek(0)
            if size != expected['size'] or digest(data) != expected['sha256']:
                raise ValueError('Corrupt restored object: ' + key)
