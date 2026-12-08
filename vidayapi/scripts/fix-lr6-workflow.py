#!/usr/bin/env python3
"""Replace only the obsolete LR6 docker run block in the actual checkout."""
from pathlib import Path
import argparse
import re

ROOT = Path(__file__).resolve().parents[2]
# Match the exact sequence shown in the failing Actions log, not other jobs.
OLD = [
    'docker pull "$TEST_RUNNER_IMAGE"',
    'docker run --rm -u root \\',
    '-v "$PWD:/workspace" \\',
    '-v "$PWD/$GRADLE_CACHE:/cache/.gradle" \\',
    '-e GRADLE_USER_HOME=/cache/.gradle \\',
    '"$TEST_RUNNER_IMAGE" lr6',
]
NEW = 'bash scripts/run-lr6-ci.sh'

def patch(source):
    lines = source.splitlines(keepends=True)
    matches = [i for i in range(len(lines)-len(OLD)+1)
               if [line.strip() for line in lines[i:i+len(OLD)]] == OLD]
    if len(matches) == 0 and sum(line.strip() == NEW for line in lines) == 1:
        return source
    if len(matches) != 1:
        raise SystemExit(f'Expected exactly one obsolete LR6 block, found {len(matches)}. No changes written.')
    i = matches[0]
    indent = re.match(r'^\s*', lines[i]).group()
    eol = '\r\n' if lines[i].endswith('\r\n') else '\n'
    lines[i:i+len(OLD)] = [indent + NEW + eol]
    return ''.join(lines)

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--check', action='store_true')
    args = p.parse_args()
    path = ROOT / '.github/workflows/ci.yml'
    if not path.is_file():
        raise SystemExit(f'Not found: {path}. Extract the archive at the viday repository root.')
    original = path.read_bytes().decode('utf-8')
    revised = patch(original)
    if args.check:
        if original != revised:
            raise SystemExit('LR6 workflow still uses standalone docker run')
    elif original != revised:
        path.write_bytes(revised.encode('utf-8'))
    print(f'{path}: LR6 workflow uses scripts/run-lr6-ci.sh')

if __name__ == '__main__':
    main()
