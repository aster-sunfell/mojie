#!/usr/bin/env python3
"""Coordinated backup; deployment can retain the freeze with --keep-stopped."""
import argparse
import hashlib
import json
import pathlib
import subprocess

import object_backup


def sha256(path):
    digest = hashlib.sha256()
    with path.open('rb') as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()


def backup(compose, output, database='mojie', user='mojie', keep_stopped=False):
    output = pathlib.Path(output).resolve()
    output.mkdir(parents=True, exist_ok=False, mode=0o700)
    running = subprocess.check_output([*compose, 'ps', '--status', 'running', '--services'], text=True).split()
    backend_running = 'backend' in running
    try:
        if backend_running:
            subprocess.run([*compose, 'stop', '-t', '60', 'backend'], check=True)
        postgres = subprocess.check_output([*compose, 'ps', '-q', 'postgres'], text=True).strip()
        if not postgres:
            raise RuntimeError('Backup requires running PostgreSQL')
        manifest = object_backup.skill_manifest(compose, user, database)
        with (output / 'postgres.dump').open('wb') as target:
            subprocess.run(['docker', 'exec', postgres, 'pg_dump', '-U', user, '-d', database, '-Fc'], stdout=target, check=True)
        manifest['objects'] = object_backup.snapshot(compose, output / 'objects.zip')
        object_backup.verify_references(manifest)
        (output / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
        completed = {'schemaVersion': 3, 'files': {name: {'size': (output / name).stat().st_size, 'sha256': sha256(output / name)} for name in ('manifest.json', 'postgres.dump', 'objects.zip')}}
        temporary = output / 'complete.json.tmp'
        temporary.write_text(json.dumps(completed, indent=2) + '\n')
        temporary.replace(output / 'complete.json')
    finally:
        if not keep_stopped and backend_running:
            subprocess.run([*compose, 'start', 'backend'], check=True)
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--compose-file', default='deploy/compose.prod.yaml')
    parser.add_argument('--env-file', default='deploy/.env.prod')
    parser.add_argument('--project', default='mojie-prod')
    parser.add_argument('--database', default='mojie')
    parser.add_argument('--db-user', default='mojie')
    parser.add_argument('--output', required=True)
    parser.add_argument('--keep-stopped', action='store_true', help='Deployment owns resuming services, including on backup failure')
    args = parser.parse_args()
    compose = ['docker', 'compose', '--env-file', args.env_file, '-f', args.compose_file, '-p', args.project]
    with object_backup.local_backend_stopped(args.compose_file):
        print(backup(compose, args.output, args.database, args.db_user, args.keep_stopped))


if __name__ == '__main__':
    main()
