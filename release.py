"""Prepare update metadata locally, or explicitly build and publish an immutable-named GitHub release."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

import build as builder

ROOT = Path(__file__).resolve().parent
REPOSITORY = 'DJAF666/afei-detector'
APK_NAME = 'afei-detector.apk'
METADATA_NAME = 'update.properties'
METADATA = ROOT / 'build' / METADATA_NAME
MAX_APK_BYTES = 64 * 1024 * 1024
ANDROID = '{http://schemas.android.com/apk/res/android}'


def run(*args):
    result = subprocess.run(args, cwd=ROOT, check=True, stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, encoding='utf-8')
    return result.stdout.strip()


def api(endpoint, *args, missing=False):
    result = subprocess.run(['gh', 'api', endpoint, *args], cwd=ROOT,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, encoding='utf-8')
    if result.returncode:
        if missing and '(HTTP 404)' in result.stderr:
            return None
        raise RuntimeError('GitHub API failed: ' + endpoint + ' (exit ' + str(result.returncode) + ')')
    return json.loads(result.stdout)


def manifest_version():
    manifest = ET.parse(ROOT / 'AndroidManifest.xml').getroot()
    name = manifest.get(ANDROID + 'versionName', '')
    code = manifest.get(ANDROID + 'versionCode', '')
    if manifest.get('package') != builder.PACKAGE or not re.fullmatch(r'[0-9]{1,4}\.[0-9]{1,4}(?:\.[0-9]{1,4})?', name):
        raise ValueError('Invalid package or display version in AndroidManifest.xml')
    if not re.fullmatch(r'[1-9][0-9]{0,9}', code) or not 4 <= int(code) <= 2_100_000_000:
        raise ValueError('versionCode must be between 4 and 2100000000')
    return name, int(code), 'v' + name


def prepare(name, code, tag):
    apk = builder.OUTPUT
    size = apk.stat().st_size
    if not 0 < size <= MAX_APK_BYTES:
        raise ValueError('APK is empty or exceeds the application update limit')
    tools, _, _ = builder.sdk_paths()
    badging = run(tools / 'aapt2.exe', 'dump', 'badging', apk)
    expected = f"package: name='{builder.PACKAGE}' versionCode='{code}' versionName='{name}'"
    if expected not in badging:
        raise ValueError('APK metadata differs from the source manifest; build the current source first')
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    text = (f'packageName={builder.PACKAGE}\nversionCode={code}\nversionName={name}\n'
            f'tag={tag}\napkSize={size}\nsha256={digest}\n')
    METADATA.parent.mkdir(exist_ok=True)
    METADATA.write_text(text, encoding='utf-8', newline='\n')
    print('Prepared:', METADATA, 'APK bytes:', size, 'SHA-256:', digest)
    return size, digest


def source_head():
    run('git', 'ls-files', '--error-unmatch', 'release.py', 'docs/prd/version-update.md')
    status = run('git', 'status', '--porcelain=v1', '--untracked-files=all')
    for line in status.splitlines():
        if line == '?? docs/prd/mrpcs-detector-analysis.md':
            continue  # This specifically excluded analysis document is never staged or uploaded.
        raise RuntimeError('Source tree is not clean; commit only the intended release changes first')
    head = run('git', 'rev-parse', 'HEAD')
    if head != run('git', 'rev-parse', 'origin/main'):
        raise RuntimeError('HEAD does not match origin/main; synchronize the intended commit first')
    remote = api(f'repos/{REPOSITORY}/git/ref/heads/main')
    if remote['object']['sha'] != head:
        raise RuntimeError('HEAD has not been pushed to GitHub main')
    if api(f'repos/{REPOSITORY}')['private']:
        raise RuntimeError('Anonymous in-app updates require the approved public release repository')
    return head


def require_new_tag(tag):
    if release_by_tag(tag) is not None:
        raise RuntimeError('Release already exists; no published or draft assets will be overwritten')
    references = api(f'repos/{REPOSITORY}/git/matching-refs/tags/{tag}')
    if any(item['ref'] == 'refs/tags/' + tag for item in references):
        raise RuntimeError('Git tag already exists; this script never retargets tags')


def release_by_tag(tag):
    matches = []
    for page in range(1, 101):
        releases = api(f'repos/{REPOSITORY}/releases?per_page=100&page={page}')
        matches.extend(item for item in releases if item['tag_name'] == tag)
        if len(matches) > 1:
            raise RuntimeError('Multiple releases have the requested tag; select nothing automatically')
        if len(releases) < 100:
            return matches[0] if matches else None
    raise RuntimeError('Release listing exceeds the safety limit')


def require_draft(release_id, tag, head):
    if release_id <= 0:
        raise ValueError('Draft release id must be positive')
    draft = api(f'repos/{REPOSITORY}/releases/{release_id}')
    if (not draft['draft'] or draft['prerelease'] or draft['tag_name'] != tag
            or draft['target_commitish'] != head):
        raise RuntimeError('Draft tag, target commit or publication state differs from the intended source')
    return draft


def require_empty_draft(release_id, tag, head):
    draft = require_draft(release_id, tag, head)
    if draft['assets']:
        raise RuntimeError('Draft already has assets; inspect it manually, nothing will be replaced')
    return draft


def display_tuple(name):
    if not re.fullmatch(r'[0-9]{1,4}\.[0-9]{1,4}(?:\.[0-9]{1,4})?', name):
        raise ValueError('Invalid published version name')
    parts = tuple(int(part) for part in name.split('.'))
    return parts + (0,) * (3 - len(parts))


def previous_metadata(release):
    assets = [asset for asset in release['assets'] if asset['name'] == METADATA_NAME]
    if not assets:
        return None
    if len(assets) != 1 or not 0 < assets[0]['size'] <= 16 * 1024:
        raise ValueError('Invalid published update metadata asset')
    text = run('gh', 'api', f'repos/{REPOSITORY}/releases/assets/{assets[0]["id"]}',
               '-H', 'Accept: application/octet-stream')
    fields = {}
    for line in text.splitlines():
        if not line.strip() or line.lstrip().startswith('#'):
            continue
        key, separator, value = line.partition('=')
        if not separator or key in fields:
            raise ValueError('Malformed published update metadata')
        fields[key] = value
    return fields


def require_increasing(name, code):
    latest = api(f'repos/{REPOSITORY}/releases/latest', missing=True)
    previous = previous_metadata(latest) if latest is not None else None
    if previous is None:
        if (name, code) != ('1.00', 4):
            raise ValueError('Only the 1.00/code4 baseline may migrate a repository without update metadata')
        return
    if previous.get('packageName') != builder.PACKAGE or previous.get('tag') != latest['tag_name']:
        raise ValueError('Published update identity mismatch')
    if code <= int(previous['versionCode']) or display_tuple(name) <= display_tuple(previous['versionName']):
        raise ValueError('Both versionCode and display version must increase after the baseline')


def create_draft(name, tag, head):
    notes = f'阿飞检测 {name}\n源码提交：{head}\n附带 APK 与应用更新元信息。安装需要系统确认。'
    run('gh', 'release', 'create', tag, '--repo', REPOSITORY, '--draft', '--target', head,
        '--title', '阿飞检测 ' + name, '--notes', notes)
    draft = release_by_tag(tag)
    if draft is None:
        raise RuntimeError('Created draft does not match the intended source commit')
    require_draft(draft['id'], tag, head)
    return draft['id']


def upload_assets(tag):
    folder = ROOT / 'build' / 'release-assets'
    folder.mkdir(exist_ok=True)
    apk = folder / APK_NAME
    shutil.copyfile(builder.OUTPUT, apk)
    run('gh', 'release', 'upload', tag, str(apk) + '#阿飞检测.apk', str(METADATA), '--repo', REPOSITORY)


def verify_assets(release_id, size, digest):
    release = api(f'repos/{REPOSITORY}/releases/{release_id}')
    expected = {APK_NAME: size, METADATA_NAME: METADATA.stat().st_size}
    assets = release['assets']
    if not release['draft'] or len(assets) != len(expected):
        raise RuntimeError('Release is not an intact two-asset draft')
    hashes = {APK_NAME: digest, METADATA_NAME: hashlib.sha256(METADATA.read_bytes()).hexdigest()}
    for asset in assets:
        if asset['name'] not in expected or asset['state'] != 'uploaded' or asset['size'] != expected.pop(asset['name']):
            raise RuntimeError('Uploaded release asset name, state or size differs')
        if asset.get('digest') and asset['digest'] != 'sha256:' + hashes[asset['name']]:
            raise RuntimeError('Uploaded release asset digest differs')
    if expected:
        raise RuntimeError('Required release asset is missing')


def upload_empty_draft(release_id, tag, head, size, digest):
    require_empty_draft(release_id, tag, head)
    upload_assets(tag)
    verify_assets(release_id, size, digest)


def publish(name, code, tag, resume_id=None):
    head = source_head()
    if resume_id is None:
        require_new_tag(tag)
    else:
        existing = release_by_tag(tag)
        if existing is None or existing['id'] != resume_id:
            raise RuntimeError('Requested draft is not the unique release for the current tag')
        require_empty_draft(resume_id, tag, head)
    require_increasing(name, code)
    subprocess.run([sys.executable, '-B', '-X', 'utf8', str(ROOT / 'build.py')], cwd=ROOT, check=True)
    if source_head() != head or manifest_version() != (name, code, tag):
        raise RuntimeError('Source changed during the release build')
    size, digest = prepare(name, code, tag)
    release_id = create_draft(name, tag, head) if resume_id is None else resume_id
    upload_empty_draft(release_id, tag, head, size, digest)
    require_draft(release_id, tag, head)
    release = api(f'repos/{REPOSITORY}/releases/{release_id}', '--method', 'PATCH',
                  '-F', 'draft=false', '-f', 'make_latest=true')
    if release['draft'] or release['prerelease'] or release['tag_name'] != tag:
        raise RuntimeError('Published release state differs from the intended stable version')
    latest = api(f'repos/{REPOSITORY}/releases/latest')
    if latest['id'] != release_id:
        raise RuntimeError('Published release is not GitHub Latest; verify publication before proceeding')
    print('Published:', release['html_url'], 'commit:', head)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--prepare-only', action='store_true', help='Only verify local APK metadata and write build/update.properties')
    mode.add_argument('--publish', action='store_true', help='Verify pushed source, build, draft, upload, verify and publish as Latest')
    mode.add_argument('--resume-draft', type=int, metavar='ID',
                      help='Explicitly resume a matching empty draft; existing assets always stop publication')
    args = parser.parse_args()
    name, code, tag = manifest_version()
    if args.prepare_only:
        prepare(name, code, tag)
    else:
        publish(name, code, tag, args.resume_draft)


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, RuntimeError, KeyError, ET.ParseError, subprocess.CalledProcessError) as error:
        sys.exit(f'Release stopped: {error}. Any created draft is retained; nothing is overwritten or automatically deleted.')
