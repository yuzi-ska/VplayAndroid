"""Build the pinned arm64 ISO reader with Python 3.12+ and Android NDK r26b."""
from pathlib import Path
import argparse
import hashlib
import platform
import re
import shutil
import subprocess
import tarfile
import urllib.request


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--ndk', type=Path, required=True)
    parser.add_argument('--source-cache', type=Path)
    args = parser.parse_args()
    base = Path(__file__).resolve().parent
    root = base.parent.parent
    work = root / 'build/bluray'
    work.mkdir(parents=True, exist_ok=True)
    packages = [
        ('libbluray-1.5.0', 'https://download.videolan.org/pub/videolan/libbluray/1.5.0/',
         'f676408e91a5d321abf8b8d4dfdae36205c297dab5c54c3ec519639025f474a2'),
        ('libudfread-1.2.0', 'https://download.videolan.org/pub/videolan/libudfread/',
         'bb477cbd4cfbfc7787d9d05b71ee5e70430f5cfebf1297497f7e83547958050f'),
    ]
    for name, url, digest in packages:
        archive = work / (name + '.tar.xz')
        if not archive.exists():
            cached = args.source_cache / archive.name if args.source_cache else None
            if cached and cached.exists():
                shutil.copyfile(cached, archive)
            else:
                with urllib.request.urlopen(url + archive.name, timeout=30) as response:
                    archive.write_bytes(response.read())
        if hashlib.sha256(archive.read_bytes()).hexdigest() != digest:
            raise ValueError('Source checksum mismatch: ' + archive.name)
        # Always rebuild from the verified archive, rather than trusting an edited extraction.
        with tarfile.open(archive) as source:
            source.extractall(work, filter='data')
    bluray, udf = [work / entry[0] for entry in packages]
    generated = work / 'include'
    (generated / 'udfread').mkdir(parents=True, exist_ok=True)
    for name in ['udfread.h', 'blockinput.h']:
        shutil.copyfile(udf / 'src' / name, generated / 'udfread' / name)
    version = (bluray / 'src/libbluray/bluray-version.h.in').read_text()
    for key, value in [('MAJOR', '1'), ('MINOR', '5'), ('MICRO', '0')]:
        version = version.replace('@BLURAY_VERSION_' + key + '@', value)
    (generated / 'bluray-version.h').write_text(version)
    features = ['DIRENT_H', 'DLFCN_H', 'MNTENT_H', 'STRINGS_H', 'SYS_TIME_H', 'DLADDR',
                'PTHREAD_H', 'UNISTD_H', 'FCNTL_H', 'LIBUDFREAD']
    (generated / 'config.h').write_text('#define VERSION "1.5.0"\n' +
                                      ''.join('#define HAVE_' + f + ' 1\n' for f in features))
    source_list = (bluray / 'src/meson.build').read_text().split('# Platform-specific source files')[0]
    sources = [bluray / 'src' / name for name in dict.fromkeys(re.findall(r"'([^']+\.c)'", source_list))
               if '/bdj/' not in name and name != 'libbluray/bluray.c']
    sources += [bluray / 'src/file' / name for name in
                ['dir_posix.c', 'dirs_xdg.c', 'dl_posix.c', 'file_posix.c', 'mount.c']]
    sources += [udf / 'src' / name for name in ['udfread.c', 'ecma167.c', 'default_blockinput.c']]
    sources += [base / 'bluray_jni.c', base / 'bdj_disabled.c']
    host = {'Windows': 'windows-x86_64', 'Linux': 'linux-x86_64', 'Darwin': 'darwin-x86_64'}[platform.system()]
    toolchain = args.ndk.resolve() / 'toolchains/llvm/prebuilt' / host
    extension = '.exe' if host.startswith('windows') else ''
    output = root / 'app/src/main/jniLibs/arm64-v8a/libblurayJNI.so'
    output.parent.mkdir(parents=True, exist_ok=True)
    flags = ['--target=aarch64-none-linux-android26', '--sysroot=' + (toolchain / 'sysroot').as_posix(),
             '-ffile-prefix-map=' + root.as_posix() + '=.',
             '-shared', '-fPIC', '-Oz', '-ffunction-sections', '-fdata-sections', '-fvisibility=hidden',
             '-Wl,--gc-sections', '-Wl,--no-undefined', '-Wl,-z,max-page-size=16384', '-Wl,--build-id=sha1',
             '-DHAVE_CONFIG_H=1', '-D_GNU_SOURCE', '-I' + generated.as_posix(),
             '-I' + (bluray / 'src').as_posix(), '-I' + (bluray / 'src/libbluray').as_posix(),
             '-I' + (udf / 'src').as_posix()]
    flags += [source.as_posix() for source in sources] + ['-ldl', '-lm', '-o', output.as_posix()]
    response_file = work / 'compile.rsp'
    response_file.write_text('\n'.join('"' + value + '"' for value in flags))
    subprocess.run([str(toolchain / 'bin' / ('clang' + extension)), '@' + str(response_file)], check=True)
    subprocess.run([str(toolchain / 'bin' / ('llvm-strip' + extension)), '--strip-unneeded', str(output)], check=True)
    binary = output.read_bytes()
    if any(path.encode() in binary for path in (root.as_posix(), str(root), toolchain.as_posix(), str(toolchain))):
        raise ValueError('Native library contains a local build path')
    print(output.relative_to(root), output.stat().st_size, hashlib.sha256(output.read_bytes()).hexdigest())


if __name__ == '__main__':
    main()
