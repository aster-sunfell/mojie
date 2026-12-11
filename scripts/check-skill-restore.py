#!/usr/bin/env python3
"""Restore a contract-4 backup into an isolated production Compose project."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
import uuid

from mojie_deploy import DockerDriver, validate_initial_storage, write_json


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--backup', required=True, type=Path)
    p.add_argument('--env-file', default='deploy/.env.prod')
    p.add_argument('--compose-file', default='deploy/compose.prod.yaml')
    args = p.parse_args()
    project = 'mojie-restore-' + uuid.uuid4().hex[:12]
    with tempfile.TemporaryDirectory() as work:
        spec = json.loads(subprocess.check_output(['docker', 'compose', '--env-file', args.env_file,
                          '-f', args.compose_file, '-p', project, 'config', '--format', 'json']))
        validate_initial_storage(spec, project)
        path = Path(work) / 'compose.json'
        write_json(path, spec)
        record = {'project': project, 'compose': str(path)}
        driver = DockerDriver({'root': work})
        try:
            driver.restore(record, args.backup)
            print('Verified database restore and all object hashes in ' + project)
        finally:
            driver.command(record, 'down', '-v')


if __name__ == '__main__':
    main()
