"""Promote checked desktop artifacts without waiting for another platform's runner."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory


PACKAGES = {
    'windows-x64': ('windows-x64.msi', 'windows-x64.zip'),
    'linux-x64': ('linux-x64.tar.gz',),
    'macos-x64': ('macos-x64.zip',),
}
APPLE = 'macos-arm64.zip'
NATIVE_SMOKE = 'Open the native window and use the database examples'


def gh(*arguments):
    return subprocess.check_output(['gh', *arguments], text=True)


def api(path):
    return json.loads(gh('api', path))


def output(name, value):
    print(f'{name}={value}')
    if 'GITHUB_OUTPUT' in os.environ:
        with Path(os.environ['GITHUB_OUTPUT']).open('a', encoding='utf-8') as stream:
            stream.write(f'{name}={value}\n')


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def verify(repository, tag, run_id):
    source = api(f'repos/{repository}/git/ref/tags/{tag}')['object']
    if source['type'] == 'tag':
        source = api(f'repos/{repository}/git/tags/{source["sha"]}')['object']
    require(source['type'] == 'commit', f'{tag} must resolve to a commit')
    run = api(f'repos/{repository}/actions/runs/{run_id}')
    require(run['head_sha'] == source['sha'] and run['head_branch'] == tag and run['event'] == 'push'
            and run['path'] == '.github/workflows/dy-ontop.yml' and run['status'] == 'completed',
            'The source run must be the completed Studio test workflow for this exact tag')
    jobs = api(f'repos/{repository}/actions/runs/{run_id}/jobs?filter=latest&per_page=100')['jobs']

    def passed(name, *steps, prefix=False):
        matches = [job for job in jobs if (job['name'].startswith(name) if prefix else job['name'] == name)]
        require(len(matches) == 1 and matches[0]['conclusion'] == 'success', f'Missing a successful job for {name}')
        successful = {step['name'] for step in matches[0]['steps'] if step['conclusion'] == 'success'}
        require(set(steps) <= successful, f'Missing verified steps for {name}: {set(steps) - successful}')

    for java in (11, 17):
        passed(f'action-tests ({java})', 'Verify Action runtime, same-connection queries and HTTP')
    passed('cli-demo', 'Run packaged DuckDB and Studio checks')
    passed('desktop (windows-x64, ', NATIVE_SMOKE, 'Verify Windows installation and removal', prefix=True)
    passed('desktop (linux-x64, ', NATIVE_SMOKE, 'Operate the native ontology graph and author a model through forms',
           'Drag and restore native tabs over two PostgreSQL workspaces', prefix=True)
    passed('desktop (macos-x64, ', NATIVE_SMOKE, prefix=True)

    artifacts = api(f'repos/{repository}/actions/runs/{run_id}/artifacts?per_page=100')['artifacts']
    available = {artifact['name'] for artifact in artifacts if not artifact['expired'] and artifact['digest']}
    names = {'dyontop-cli', *(f'desktop-{platform}' for platform in PACKAGES)}
    require(names <= available, f'Missing unexpired verified artifacts: {names - available}')
    output('source', source['sha'])
    output('tested_run', run_id)


def digest(path):
    with path.open('rb') as stream:
        return 'sha256:' + hashlib.file_digest(stream, 'sha256').hexdigest()


def upload(repository, tag, path, assets, *, checksum=False):
    before = assets.get(path.name)
    expected = digest(path)
    if before and before['state'] == 'uploaded' and before.get('digest') == expected:
        return
    require(before is None or checksum, f'{path.name} already exists with different bytes')
    overwrite = ('--clobber',) if before else ()
    gh('release', 'upload', tag, str(path), '--repo', repository, *overwrite)


def publish(repository, tag, append_apple):
    release = json.loads(gh('release', 'view', tag, '--repo', repository, '--json',
                            'apiUrl,isDraft,isPrerelease,tagName'))
    require(release['tagName'] == tag and release['isPrerelease'], 'Expected this Studio prerelease')
    require(not append_apple or not release['isDraft'], 'Publish the other verified platforms first')
    release_path = f'repos/{repository}/releases/{release["apiUrl"].rsplit("/", 1)[-1]}/assets?per_page=100'

    def assets():
        return {asset['name']: asset for asset in api(release_path)}

    packages = Path('packages')
    initial = [f'{tag}-cli.zip', *(f'{tag}-{suffix}' for suffixes in PACKAGES.values() for suffix in suffixes)]
    apple_name = f'{tag}-{APPLE}'

    with TemporaryDirectory(dir=Path.cwd()) as temp:
        stage = Path(temp)
        if append_apple:
            moves = {apple_name: packages / 'desktop-macos-arm64' / f'dyontop-studio-{APPLE}'}
        else:
            cli = list((packages / 'dyontop-cli').glob('dyontop-*.zip'))
            require(len(cli) == 1, 'Expected exactly one verified CLI archive')
            moves = {f'{tag}-cli.zip': cli[0]}
            for platform, suffixes in PACKAGES.items():
                for suffix in suffixes:
                    moves[f'{tag}-{suffix}'] = packages / f'desktop-{platform}' / f'dyontop-studio-{suffix}'

        current = assets()
        expected = {}
        for name, file in moves.items():
            require(file.is_file(), f'Missing tested file {file}')
            path = file.rename(stage / name)
            expected[name] = digest(path)
            upload(repository, tag, path, current)

        current = assets()
        names = sorted([*initial, apple_name] if apple_name in current else initial)
        require(set(expected) <= set(current), 'GitHub did not list all uploaded packages')
        for name in names:
            asset = current.get(name)
            require(asset and asset['state'] == 'uploaded' and re.fullmatch(r'sha256:[0-9a-f]{64}', asset['digest'] or ''),
                    f'Missing a finalized package or SHA-256 digest for {name}')
            require(name not in expected or asset['digest'] == expected[name], f'GitHub returned a different digest for {name}')
        checksum = stage / f'{tag}.sha256'
        checksum.write_text(''.join(f'{current[name]["digest"].split(":", 1)[1]}  {name}\n' for name in names), encoding='utf-8')
        upload(repository, tag, checksum, current, checksum=True)
        require(assets()[checksum.name].get('digest') == digest(checksum), 'GitHub returned a different checksum list')

    if release['isDraft']:
        gh('release', 'edit', tag, '--repo', repository, '--draft=false', '--prerelease')
    output('apple_published', str(apple_name in current).lower())
    print(f'https://github.com/{repository}/releases/tag/{tag}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=('verify', 'publish', 'append-apple'))
    args = parser.parse_args()
    manifest = json.loads(Path('.github/studio-preview-release.json').read_text(encoding='utf-8'))
    tag, run_id = manifest['tag'], manifest['tested_run']
    require(re.fullmatch(r'dyontop-studio-v\d+\.\d+\.\d+-preview\.\d+', tag), 'Expected a Studio preview tag')
    require(type(run_id) is int and run_id > 0, 'Expected a numeric Actions run ID')
    repository = os.environ['GITHUB_REPOSITORY']
    if args.operation == 'verify':
        verify(repository, tag, run_id)
    else:
        publish(repository, tag, args.operation == 'append-apple')


if __name__ == '__main__':
    main()
