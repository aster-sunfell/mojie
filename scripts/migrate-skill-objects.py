#!/usr/bin/env python3
"""Import published Skill files once while the backend is stopped."""
import argparse
from pathlib import Path
import subprocess
import tempfile
import uuid

import object_backup


def migrate(compose, source):
    running = subprocess.check_output([*compose, 'ps', '--status', 'running', '--services'], text=True).split()
    if 'backend' in running:
        raise ValueError('Stop the backend before importing Skill objects')
    manifest = object_backup.skill_manifest(compose)
    ready = {v['id'] for v in manifest['versions'] if v['status'] == 'READY'}
    objects = {}
    packages = (source / 'skills/packages').resolve()
    for f in manifest['files']:
        if f['mime'] == 'inode/directory':
            continue
        version = str(uuid.UUID(f['version_id']))
        root = packages / version
        path = (root / f['relative_path']).resolve()
        if not path.is_relative_to(root) or root.is_symlink():
            raise ValueError('Invalid source path in Skill manifest')
        if not path.is_file() and version not in ready:
            continue
        sha = f['hash'].strip()
        key = f'skills/packages/{version}/{sha}'
        if key in objects:
            continue
        with path.open('rb') as data:
            if path.stat().st_size != f['size_bytes'] or object_backup.digest(data) != sha:
                raise ValueError('Source file does not match database: ' + str(path))
            data.seek(0)
            object_backup.request(compose, object_backup.url(key), '--upload-file', '-', stdin=data)
        with tempfile.TemporaryFile() as restored:
            object_backup.request(compose, object_backup.url(key), stdout=restored)
            size = restored.tell()
            restored.seek(0)
            objects[key] = {'size': size, 'sha256': object_backup.digest(restored)}
            if objects[key] != {'size': f['size_bytes'], 'sha256': sha}:
                raise ValueError('Object read-back failed: ' + key)
    object_backup.verify_references(dict(manifest, objects=objects))
    return len(objects)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', type=Path, required=True, help='Old data root containing skills/packages')
    parser.add_argument('--compose-file', default='deploy/compose.yaml')
    parser.add_argument('--project', default='deploy')
    parser.add_argument('--env-file')
    args = parser.parse_args()
    compose = ['docker', 'compose']
    if args.env_file:
        compose.extend(['--env-file', args.env_file])
    compose.extend(['-f', args.compose_file, '-p', args.project])
    with object_backup.local_backend_stopped(args.compose_file):
        print(f'Verified {migrate(compose, args.source)} objects')
