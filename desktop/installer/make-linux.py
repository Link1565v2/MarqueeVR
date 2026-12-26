"""Makes the Linux version's packages, on Windows or Linux, without root:

    StormLight-Linux-<version>.deb            Debian, Ubuntu, Mint
    StormLight-Linux-<version>.pkg.tar.zst    Arch, Manjaro
    StormLight-Linux-<version>.tar.gz         any other, in a folder of the user's own
    PKGBUILD                                  for people who would rather build Arch's package from the .tar.gz

First: gradlew :desktop:stageLinux, and tools/get-linux-java.ps1 once. Then: python desktop/installer/make-linux.py
Options: --dist <folder> (dist), --version <version> (gradle.properties), --test (StormLight Test), --only deb,arch,folder
"""
import argparse, gzip, hashlib, io, os, re, shutil, subprocess, tarfile, tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
STAGE = ROOT / 'desktop/build/linux'
JAVA = ROOT / 'desktop/native-linux/jre.tar.gz'
PAGE = 'https://github.com/Link1565v2/StormLight-Public'
ABOUT = 'Unofficial Plex cinema for VR headsets and the monitor'
SIZES = (16, 24, 32, 48, 64, 128, 256)
WHEN = int(os.environ.get('SOURCE_DATE_EPOCH', 0)) or None

# What the programs inside look for on the system. Debian's own newer names (…t64) stand in for these.
DEB_NEEDS = '''libc6 (>= 2.28), libstdc++6, libmpv2 | libmpv1, libgl1, libpulse0, libasound2, libfontconfig1, libfreetype6, libx11-6, libxext6,
 libxi6, libxrender1, libxtst6, libxrandr2, libxinerama1, libxcursor1, libxcomposite1, libxdamage1, libxfixes3, libxcb1, libxkbcommon0,
 libnss3, libnspr4, libdbus-1-3, libglib2.0-0, libatk1.0-0, libatk-bridge2.0-0, libatspi2.0-0, libcups2, libdrm2, libgbm1, libexpat1,
 libcairo2, libpango-1.0-0, libudev1, xdg-utils'''.replace('\n', '')
ARCH_NEEDS = '''glibc gcc-libs mpv libglvnd libpulse alsa-lib fontconfig freetype2 libx11 libxext libxi libxrender libxtst libxrandr libxinerama
 libxcursor libxcomposite libxdamage libxfixes libxcb libxkbcommon nss nspr dbus glib2 at-spi2-core libcups libdrm mesa expat cairo pango
 systemd-libs xdg-utils'''.split()


class Tree:
    """The files of a package: name -> (mode, bytes or a path, or a link's target)."""

    def __init__(self):
        self.files = {}

    def add(self, name, data, mode=0o644):
        self.files[name] = (mode, data, None)

    def link(self, name, target):
        self.files[name] = (0o777, b'', target)

    def under(self, folder, other):
        for name, entry in other.files.items():
            self.files[f'{folder}/{name}'] = entry

    def size(self):
        return sum(len(d) if isinstance(d, bytes) else d.stat().st_size for _, d, _ in self.files.values())

    def write(self, tar, start='', first=()):
        """Every folder is written before what is in it, all of them root's."""
        done = set()
        for name in [*first, *sorted(n for n in self.files if n not in first)]:
            parts = name.split('/')[:-1]
            for i in range(1, len(parts) + 1):
                folder = '/'.join(parts[:i])
                if folder not in done:
                    done.add(folder)
                    self._put(tar, start + folder, 0o755, b'', None, folder=True)
            mode, data, link = self.files[name]
            self._put(tar, start + name, mode, data, link)

    @staticmethod
    def _put(tar, name, mode, data, link, folder=False):
        info = tarfile.TarInfo(name)
        info.mode, info.uname, info.gname, info.mtime = mode, 'root', 'root', STAMP
        if folder:
            info.type = tarfile.DIRTYPE
            tar.addfile(info)
        elif link:
            info.type, info.linkname = tarfile.SYMTYPE, link
            tar.addfile(info)
        elif isinstance(data, bytes):
            info.size = len(data)
            tar.addfile(info, io.BytesIO(data))
        else:
            info.size = data.stat().st_size
            with open(data, 'rb') as file:
                tar.addfile(info, file)


def text(path, **words):
    """A script or a text of ours, with Linux line ends however Git checked it out."""
    found = path.read_text('utf-8').replace('\r\n', '\n')
    for word, value in words.items():
        found = found.replace(f'@{word}@', value)
    return found.encode()


def unpack(archive, tree, folder, temp, strip, keep=lambda name: True):
    """Another archive's files into the tree, with the modes and links they have there."""
    with tarfile.open(archive) as tar:
        for info in tar:
            name = '/'.join(info.name.split('/')[strip:]).removeprefix('./')
            if not name or info.isdir() or not keep(name):
                continue
            if '..' in name.split('/') or name.startswith('/'):
                raise SystemExit(f'{archive} has a file outside its own folder: {name}')
            if info.issym():
                tree.link(f'{folder}/{name}', info.linkname)
            elif info.isfile() or info.islnk():
                out = temp / folder / name
                out.parent.mkdir(parents=True, exist_ok=True)
                with tar.extractfile(info) as source, open(out, 'wb') as to:
                    shutil.copyfileobj(source, to)
                tree.add(f'{folder}/{name}', out, 0o755 if info.mode & 0o111 else 0o644)


def app(kind, temp, base, version, test):
    """StormLight's own folder."""
    tree = Tree()
    tree.files.update(base.files)
    tree.add('package', f'{kind}\n'.encode())
    tree.add('version', f'{version}\n'.encode())
    if test:
        tree.add('test-build', b'')
    return tree


def base(temp, test):
    tree = Tree()
    linux = HERE / 'linux'
    tree.add('stormlight', text(linux / 'stormlight'), 0o755)
    tree.add('LICENSE', text(ROOT / 'LICENSE'))
    for jar in sorted((STAGE / 'lib').glob('*.jar')):
        tree.add(f'lib/{jar.name}', jar)
    # Chromium's own words in English only, as on Windows, and not its set-uid sandbox, which it isn't run with.
    unpack(STAGE / 'jcef.tar.gz', tree, 'jcef', temp, 0,
           lambda n: n != 'chrome-sandbox' and (not n.startswith('locales/') or n in ('locales/en-US.pak', 'locales/en-GB.pak')))
    tree.add('jcef/install.lock', b'')  # (jcefmaven's sign that these files are complete)
    unpack(JAVA, tree, 'runtime', temp, 1, lambda n: not n.startswith('man/'))
    for picture in ('portrait', 'wide', 'hero', 'logo'):
        tree.add(f'steam/{picture}.png', HERE / f'steam/{picture}.png')
    tree.add('icon.png', icon(256, test))
    return tree


def icon(size, test):
    return ROOT / f"desktop/src/main/resources/brand/{'test-' if test else ''}icon-{size}.png"


def menu(id, name, exec):
    return text(HERE / 'linux/stormlight.desktop', EXEC=exec, NAME=name, ID=id)


def system(tree, id, name, test, licence):
    """The same, as a system has it: in /opt, with a command, a menu entry and icons."""
    whole = Tree()
    whole.under(f'opt/{id}', tree)
    whole.link(f'usr/bin/{id}', f'/opt/{id}/stormlight')
    whole.add(f'usr/share/applications/{id}.desktop', menu(id, name, f'/usr/bin/{id}'))
    for size in SIZES:
        whole.add(f'usr/share/icons/hicolor/{size}x{size}/apps/{id}.png', icon(size, test))
    whole.add(licence, text(ROOT / 'LICENSE') if 'licenses' in licence else COPYRIGHT.encode())
    return whole


COPYRIGHT = f'''Format: https://www.debian.org/doc/packaging-manuals/copyright-format/1.0/
Upstream-Name: StormLight
Source: {PAGE}

Files: *
Copyright: StormLight's authors
License: AGPL-3.0
 The whole licence is in the LICENSE file of StormLight's folder in /opt.
 The Java runtime, Chromium and the libraries it comes with have their own
 licences: in runtime/legal, in jcef and in the jars. {PAGE}
 names them.
'''


def bsdtar():
    for name in (os.path.join(os.environ.get('WINDIR', ''), 'System32', 'tar.exe'), 'bsdtar'):
        found = shutil.which(name)
        if found:
            return found


def compress(tar, to, how):
    """[tar] as .zst or .xz: with the system's own tool, on every core."""
    tool = shutil.which('zstd' if how == 'zst' else 'xz')
    if tool:
        with open(to, 'wb') as out:
            subprocess.run([tool, '-T0', '-15' if how == 'zst' else '-6', '-c', tar], stdout=out, check=True)
    elif bsdtar():
        options = 'zstd:compression-level=15,zstd:threads=0' if how == 'zst' else 'xz:compression-level=6,xz:threads=0'
        subprocess.run([bsdtar(), '-c', '--zstd' if how == 'zst' else '-J', '--options', options, '--format', 'pax', '-f', to, f'@{tar}'], check=True)
    else:
        raise SystemExit(f'Nothing here makes .{how} files: install zstd and xz.')


def deb(tree, id, name, version, to, temp):
    whole = system(tree, id, name, id != 'stormlight', f'usr/share/doc/{id}/copyright')
    plain = temp / 'data.tar'
    with tarfile.open(plain, 'w', format=tarfile.GNU_FORMAT) as tar:
        whole.write(tar, './')
    data = temp / 'data.tar.xz'
    compress(plain, data, 'xz')
    plain.unlink()
    control = Tree()
    control.add('control', f'''Package: {id}
Version: {version}
Architecture: amd64
Maintainer: StormLight
Installed-Size: {whole.size() // 1024}
Depends: {DEB_NEEDS}
Recommends: pipewire-pulse | pulseaudio, fonts-dejavu-core | fonts-noto-core
Section: video
Priority: optional
Homepage: {PAGE}
Description: {ABOUT}
 A cinema for films from a Plex server, folders and network shares, seen with
 a VR headset (through SteamVR, Monado or another OpenXR runtime) or on the
 monitor with a mouse and keyboard. Not made or supported by Plex.
'''.encode())
    packed = io.BytesIO()
    with tarfile.open(fileobj=packed, mode='w:gz', format=tarfile.GNU_FORMAT) as tar:
        control.write(tar, './')
    # A .deb is an "ar" archive of these three.
    with open(to, 'wb') as out:
        out.write(b'!<arch>\n')
        for member, size, source in (('debian-binary', 4, io.BytesIO(b'2.0\n')), ('control.tar.gz', len(packed.getvalue()), io.BytesIO(packed.getvalue())),
                                     ('data.tar.xz', data.stat().st_size, open(data, 'rb'))):
            out.write(f'{member:<16}{STAMP:<12}{0:<6}{0:<6}{"100644":<8}{size:<10}`\n'.encode())
            with source:
                shutil.copyfileobj(source, out)
            if size % 2:
                out.write(b'\n')


def arch(tree, id, name, version, to, temp):
    whole = system(tree, id, name, id != 'stormlight', f'usr/share/licenses/{id}/LICENSE')
    whole.add('.PKGINFO', '\n'.join([
        f'pkgname = {id}', f'pkgbase = {id}', f'pkgver = {version}-1', f'pkgdesc = {ABOUT}', f'url = {PAGE}', f'builddate = {STAMP}',
        'packager = StormLight', f'size = {whole.size()}', 'arch = x86_64', 'license = AGPL-3.0-only',
        *(f'depend = {n}' for n in ARCH_NEEDS), 'optdepend = pipewire-pulse: choosing speakers and microphones', '']).encode())
    plain = temp / 'arch.tar'
    with tarfile.open(plain, 'w', format=tarfile.PAX_FORMAT) as tar:
        whole.write(tar, first=('.PKGINFO',))
    compress(plain, to, 'zst')
    plain.unlink()


def folder(tree, id, name, version, to, temp):
    whole = Tree()
    whole.under('StormLight', tree)
    for script in ('install.sh', 'uninstall.sh', 'update.sh'):
        whole.add(f'StormLight/{script}', text(HERE / 'linux' / script), 0o755)
    whole.add('StormLight/menu.desktop', text(HERE / 'linux/stormlight.desktop'))
    for size in SIZES:
        whole.add(f'StormLight/icons/{size}.png', icon(size, id != 'stormlight'))
    with open(to, 'wb') as out, gzip.GzipFile('', 'wb', 6, out, mtime=STAMP) as packed, tarfile.open(fileobj=packed, mode='w', format=tarfile.GNU_FORMAT) as tar:
        whole.write(tar)


def pkgbuild(version, archive):
    needs = ' '.join(ARCH_NEEDS)
    sha = hashlib.file_digest(open(archive, 'rb'), 'sha256').hexdigest()
    return f'''# StormLight for Arch, from the release's own .tar.gz. Build and install it with: makepkg -si
pkgname=stormlight
pkgver={version}
pkgrel=1
pkgdesc='{ABOUT}'
arch=('x86_64')
url='{PAGE}'
license=('AGPL-3.0-only')
depends=({needs})
optdepends=('pipewire-pulse: choosing speakers and microphones')
options=('!strip' '!debug')
source=("$url/releases/download/v$pkgver/StormLight-Linux-$pkgver.tar.gz")
sha256sums=('{sha}')

package() {{
  cd "$srcdir/StormLight"
  install -d "$pkgdir/opt/stormlight" "$pkgdir/usr/bin" "$pkgdir/usr/share/applications"
  cp -r --no-preserve=ownership jcef lib runtime steam icon.png LICENSE stormlight version "$pkgdir/opt/stormlight/"
  echo arch > "$pkgdir/opt/stormlight/package"
  ln -s /opt/stormlight/stormlight "$pkgdir/usr/bin/stormlight"
  sed -e 's|@EXEC@|/usr/bin/stormlight|' -e 's|@NAME@|StormLight|' -e 's|@ID@|stormlight|' menu.desktop > "$pkgdir/usr/share/applications/stormlight.desktop"
  for size in {' '.join(map(str, SIZES))}; do
    install -Dm644 "icons/$size.png" "$pkgdir/usr/share/icons/hicolor/${{size}}x$size/apps/stormlight.png"
  done
  install -Dm644 LICENSE "$pkgdir/usr/share/licenses/stormlight/LICENSE"
}}
'''


def main():
    global STAMP
    args = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    args.add_argument('--dist', type=Path, default=ROOT / 'dist')
    args.add_argument('--version')
    args.add_argument('--test', action='store_true')
    args.add_argument('--only', default='deb,arch,folder')
    args = args.parse_args()
    version = args.version or re.search(r'^stormlight\.version=(\d+\.\d+\.\d+)\s*$', (ROOT / 'gradle.properties').read_text(), re.M)[1]
    if not (STAGE / 'jcef.tar.gz').is_file():
        raise SystemExit('Build the parts first: gradlew :desktop:stageLinux')
    if not JAVA.is_file():
        raise SystemExit("The Linux version's Java is missing: run tools/get-linux-java.ps1")
    STAMP = WHEN or int(max(p.stat().st_mtime for p in (STAGE / 'lib').glob('*.jar')))
    id, name = ('stormlight-test', 'StormLight Test') if args.test else ('stormlight', 'StormLight')
    args.dist.mkdir(parents=True, exist_ok=True)
    before = args.dist / f"StormLight-{'Test-' if args.test else ''}Linux-{version}"
    makers = {'deb': (deb, '.deb'), 'arch': (arch, '.pkg.tar.zst'), 'folder': (folder, '.tar.gz')}
    with tempfile.TemporaryDirectory(prefix='stormlight-') as temp:
        temp = Path(temp)
        common = base(temp, args.test)

        def make(kind):
            maker, ending = makers[kind]
            out = Path(f'{before}{ending}')
            mine = temp / f'work-{kind}'
            mine.mkdir()
            maker(app(kind, temp, common, version, args.test), id, name, version, out, mine)
            return out

        kinds = args.only.split(',')
        with ThreadPoolExecutor() as pool:
            for out in pool.map(make, kinds):
                print(f'{out.name}: {out.stat().st_size / 1e6:.0f} MB')
    if 'folder' in kinds and not args.test:
        (args.dist / 'PKGBUILD').write_text(pkgbuild(version, f'{before}.tar.gz'), 'utf-8', newline='\n')
        print('PKGBUILD')


if __name__ == '__main__':
    main()
