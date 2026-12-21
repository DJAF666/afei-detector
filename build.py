"""Offline Windows build. Run with --test-only to exercise the JVM suite without an SDK."""
import argparse
import ctypes
import hashlib
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parent
TEMP = ROOT / '.tmp'
OUTPUT = ROOT / 'build' / '阿飞检测.apk'
PACKAGE = 'local.maple.monitor'
PACKAGE_DIR = Path(*PACKAGE.split('.'))
ASSETS = ('assets/rules.tsv', 'assets/families.tsv')
TARGETS = {'arm64-v8a': 'aarch64-linux-android', 'armeabi-v7a': 'armv7a-linux-androideabi',
           'x86_64': 'x86_64-linux-android', 'x86': 'i686-linux-android'}
JDK = Path(os.environ['JAVA_HOME']) / 'bin' if os.environ.get('JAVA_HOME') else Path()


def run(*args, capture=False, env=None):
    result = subprocess.run(args, cwd=ROOT, check=True, env=env, stdin=subprocess.DEVNULL,
                            stdout=subprocess.PIPE if capture else None)
    if capture:
        return result.stdout.decode('utf-8', errors='replace')


def regression(work):
    classes = work / 'tests'
    classes.mkdir()
    run(JDK / 'javac.exe', '--release', '8', '-proc:none', '-encoding', 'UTF-8',
        '-classpath', classes, '-sourcepath', 'src', '-d', classes,
        *sorted((ROOT / 'test' / PACKAGE_DIR).glob('*.java')))
    run(JDK / 'java.exe', '-ea', '-cp', classes, PACKAGE + '.Regression')


def native_regression(work, clang):
    # 与 APK 共用纯辅助头文件；无 CRT 的主机回归不是 Android 系统调用实测。
    for name, entry in (('pid_scan', 'pid_test_start'), ('gpu_own', 'gpu_own_test_start'),
                        ('cross_scan', 'cross_test_start')):
        source = ROOT / 'test/native' / (name + '_test.cpp')
        object_file, program = work / (name + '.obj'), work / (name + '.exe')
        run(clang, '--target=x86_64-pc-windows-msvc', '-std=c++17', '-O2',
            '-Wall', '-Wextra', '-Wpedantic', '-Werror', '-fno-exceptions', '-fno-rtti',
            '-fno-stack-protector', '-fno-builtin', '-c', source, '-o', object_file)
        run(clang.parent / 'ld.lld.exe', '-flavor', 'link', '/entry:' + entry,
            '/subsystem:console', '/nodefaultlib', '/out:' + str(program), object_file)
        run(program)
        print(f'PASS native_{name} (shared production helpers, host exit=0)')


def sdk_paths():
    sdk = Path(os.getenv('ANDROID_HOME') or os.getenv('ANDROID_SDK_ROOT')
               or Path(os.environ['LOCALAPPDATA']) / 'Android' / 'Sdk')
    ndk = Path(os.getenv('ANDROID_NDK_HOME') or os.getenv('ANDROID_NDK_ROOT')
               or sdk / 'ndk' / '27.3.13750724')
    tools = sdk / 'build-tools' / '36.0.0'
    platform = sdk / 'platforms' / 'android-36.1' / 'android.jar'
    clang = ndk / 'toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe'
    for path in (platform, clang, tools / 'aapt2.exe', tools / 'zipalign.exe',
                 tools / 'lib/d8.jar', tools / 'lib/apksigner.jar'):
        if not path.is_file():
            raise FileNotFoundError(f'Missing Android build dependency: {path}')
    return tools, platform, clang


def android_versions():
    manifest = ET.parse(ROOT / 'AndroidManifest.xml').getroot()
    sdk = manifest.find('uses-sdk')
    if manifest.get('package') != PACKAGE or sdk is None:
        raise ValueError('AndroidManifest.xml must declare local.maple.monitor and uses-sdk')
    ns = '{http://schemas.android.com/apk/res/android}'
    return int(sdk.get(ns + 'minSdkVersion', '')), int(sdk.get(ns + 'targetSdkVersion', ''))


def resources(work, tools, platform):
    aapt = tools / 'aapt2.exe'
    run(aapt, 'compile', '--dir', 'res', '-o', work / 'res.zip')
    run(aapt, 'link', '-I', platform, '--manifest', 'AndroidManifest.xml',
        '--java', work / 'generated', '-o', work / 'base.apk', work / 'res.zip')


def dex(work, tools, platform, minimum):
    classes = work / 'classes'
    classes.mkdir()
    sources = sorted((ROOT / 'src' / PACKAGE_DIR).rglob('*.java'))
    run(JDK / 'javac.exe', '--release', '8', '-encoding', 'UTF-8', '-proc:none',
        '-classpath', platform, '-d', classes, *sources, *sorted((work / 'generated').rglob('*.java')))
    with ZipFile(work / 'classes.jar', 'w') as jar:
        for file in sorted(classes.rglob('*.class')):
            jar.write(file, file.relative_to(classes).as_posix())
    dest = work / 'dex'
    dest.mkdir()
    run(JDK / 'java.exe', '-cp', tools / 'lib/d8.jar', 'com.android.tools.r8.D8',
        '--release', '--min-api', str(minimum), '--lib', platform,
        '--output', dest, work / 'classes.jar')
    return sorted(dest.glob('classes*.dex'))


def native_libs(work, clang, minimum):
    result = []
    for abi, triple in TARGETS.items():
        dest = work / 'lib' / abi / 'libobservations.so'
        dest.parent.mkdir(parents=True)
        run(clang, f'--target={triple}{minimum}', '-std=c++17', '-O2', '-fPIC', '-shared',
            # 采集库仅通过返回值报告失败，不链接 C++ 异常运行时；保留正常返回的 RAII 清理。
            '-Wall', '-Wextra', '-Wpedantic', '-Werror', '-fvisibility=hidden', '-fno-exceptions', '-nostdlib++',
            '-Wl,-soname,libobservations.so', '-Wl,-z,defs,-z,max-page-size=16384', '-Wl,-s',
            'native/observations.cpp', 'native/socket_inventory.cpp', 'native/gpu_window.cpp', 'native/pid_scan.cpp',
            'native/cross_scan.cpp',
            '-ldl', '-o', dest)
        result.append(dest)
    return result


def user_protect(data, *, decrypt=False):
    # 用当前 Windows 用户的 DPAPI 保护本地测试签名，不需要写入明文口令文件。
    class Blob(ctypes.Structure):
        _fields_ = [('size', ctypes.c_uint32), ('ptr', ctypes.c_void_p)]

    crypt = ctypes.WinDLL('crypt32', use_last_error=True)
    transform = crypt.CryptUnprotectData if decrypt else crypt.CryptProtectData
    buffer = ctypes.create_string_buffer(data)
    src, out = Blob(len(data), ctypes.addressof(buffer)), Blob()
    if not transform(ctypes.byref(src), None, None, None, None, 1, ctypes.byref(out)):
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        return ctypes.string_at(out.ptr, out.size)
    finally:
        ctypes.windll.kernel32.LocalFree(ctypes.c_void_p(out.ptr))


def sign(work, tools):
    cache = TEMP / 'maple-local-test.keystore'
    store = work / 'local.p12'
    alias = 'maple-monitor-local-test'
    if cache.exists():
        password, pkcs12 = user_protect(cache.read_bytes(), decrypt=True).split(b'\n', 1)
        store.write_bytes(pkcs12)
        env = dict(os.environ, MAPLE_SIGN_PASS=password.decode('ascii'))
    else:
        password = secrets.token_hex(32)
        env = dict(os.environ, MAPLE_SIGN_PASS=password)
        run(JDK / 'keytool.exe', '-genkeypair', '-storetype', 'PKCS12', '-keystore', store,
            '-storepass:env', 'MAPLE_SIGN_PASS', '-alias', alias, '-keyalg', 'RSA',
            '-keysize', '3072', '-validity', '10000', '-dname', 'CN=MapleMonitor Local Test', env=env)
        sealed = user_protect(password.encode('ascii') + b'\n' + store.read_bytes())
        with cache.open('xb') as out:
            out.write(sealed)
    run(JDK / 'java.exe', '-jar', tools / 'lib/apksigner.jar', 'sign', '--ks', store,
        '--ks-type', 'PKCS12', '--ks-key-alias', alias, '--ks-pass', 'env:MAPLE_SIGN_PASS',
        '--v4-signing-enabled', 'false', '--out', work / 'signed.apk', work / 'aligned.apk', env=env)


def verify(apk, tools, minimum, target):
    run(tools / 'zipalign.exe', '-c', '-P', '16', '4', apk)
    run(JDK / 'java.exe', '-jar', tools / 'lib/apksigner.jar', 'verify', '--verbose', apk)
    with ZipFile(apk) as package:
        names = package.namelist()
        expected = {'AndroidManifest.xml', 'resources.arsc', 'classes.dex', *ASSETS}
        expected.update(f'lib/{abi}/libobservations.so' for abi in TARGETS)
        if not expected.issubset(names) or len(names) != len(set(names)) or package.testzip():
            raise BadZipFile('Missing, duplicate or corrupt APK entries')
        for asset in ASSETS:
            if package.read(asset) != (ROOT / asset).read_bytes():
                raise ValueError('APK asset mismatch: ' + asset)
    aapt = tools / 'aapt2.exe'
    permissions = run(aapt, 'dump', 'permissions', apk, capture=True).splitlines()
    expected_permissions = {'package: ' + PACKAGE, *(f"uses-permission: name='android.permission.{name}'"
                             for name in ('FOREGROUND_SERVICE', 'FOREGROUND_SERVICE_SPECIAL_USE', 'POST_NOTIFICATIONS',
                                          'INTERNET', 'REQUEST_INSTALL_PACKAGES'))}
    expected_permissions.add("uses-permission: name='android.permission.WRITE_EXTERNAL_STORAGE' maxSdkVersion='28'")
    if {line.strip() for line in permissions if line.strip()} != expected_permissions:
        raise ValueError('APK permissions differ from the local monitor allowlist: ' + repr(permissions))
    label = ET.parse(ROOT / 'res/values/strings.xml').findtext("string[@name='app_name']")
    info = run(aapt, 'dump', 'badging', apk, capture=True)
    for field in (f"package: name='{PACKAGE}'", f"application-label:'{label}'",
                  f"launchable-activity: name='{PACKAGE}.MainActivity'",
                  f"minSdkVersion:'{minimum}'", f"targetSdkVersion:'{target}'"):
        if field not in info:
            raise ValueError('APK metadata mismatch: ' + field)
        print(field)
    print('Verified monitor, legacy print and explicit updater permissions, rule assets, APK entries, CRCs, alignment and native ABIs:',
          ', '.join(TARGETS))


def build(work):
    tools, platform, clang = sdk_paths()
    minimum, target = android_versions()
    resources(work, tools, platform)
    dex_files = dex(work, tools, platform, minimum)
    libraries = native_libs(work, clang, minimum)
    # 只追加本次编译产物与两张规则表，原始样本、分析输出和回归类均不入包。
    with ZipFile(work / 'base.apk', 'a') as package:
        for asset in ASSETS:
            package.write(ROOT / asset, asset)
        for file in dex_files:
            package.write(file, file.name)
        for file in libraries:
            package.write(file, file.relative_to(work).as_posix())
    run(tools / 'zipalign.exe', '-P', '16', '4', work / 'base.apk', work / 'aligned.apk')
    sign(work, tools)
    apk = work / 'signed.apk'
    verify(apk, tools, minimum, target)
    OUTPUT.parent.mkdir(exist_ok=True)
    apk.replace(OUTPUT)
    print('APK:', OUTPUT, 'SHA-256:', hashlib.sha256(OUTPUT.read_bytes()).hexdigest())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--test-only', action='store_true')
    parser.add_argument('--test-native', action='store_true',
                        help='Also test native detector helpers on Windows using the installed NDK')
    args = parser.parse_args()
    TEMP.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=TEMP, prefix='build-') as folder:
        work = Path(folder)
        os.environ.update(TEMP=folder, TMP=folder, TMPDIR=folder)
        regression(work)
        if args.test_native or not args.test_only:
            native_regression(work, sdk_paths()[2])
        if not args.test_only:
            build(work)


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, BadZipFile, ET.ParseError, subprocess.CalledProcessError) as error:
        sys.exit(f'Build failed: {error}')
