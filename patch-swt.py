#!/usr/bin/env python3
"""Two small fixes to the SWT jars.

    patch-swt.py host <org.eclipse.swt_*.jar> <out.jar> <version>

        Copy the SWT host bundle with its Bundle-Version set to <version>. Each
        cocoa fragment only attaches to a host of its own generation, so an SWT
        newer than the one IPD ships needs a host that says so.

    patch-swt.py selection <swt.jar>

        TextLayout.draw() paints a fully selected line as a rectangle 0x7fffffff
        points wide. From macOS 26.1, NSBezierPath ignores a rectangle that large,
        so selected text shows no highlight. SWT 3.132 (Eclipse 4.38) uses a
        smaller width; this makes the same change to the one double constant in
        older jars and leaves newer ones alone.
        https://github.com/eclipse-platform/eclipse.platform.swt/pull/2694
"""
import os, re, struct, sys, tempfile, zipfile

LAYOUT = 'org/eclipse/swt/graphics/TextLayout.class'
HUGE = b'\x06' + struct.pack('>d', float(0x7fffffff))     # CONSTANT_Double
SANE = b'\x06' + struct.pack('>d', 1.0e7)
FIXED_IN = (3, 132)


def rewrite(src, dst, change):
    """Copy a jar, passing each entry through change(name, data) -> data or None."""
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(os.path.abspath(dst)))
    os.close(fd)
    try:
        with zipfile.ZipFile(src) as zin, zipfile.ZipFile(tmp, 'w', zipfile.ZIP_DEFLATED) as zout:
            for item in zin.infolist():
                data = change(item.filename, zin.read(item))
                if data is not None:
                    zout.writestr(item, data)
        os.chmod(tmp, 0o644)
        os.replace(tmp, dst)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)


def manifest_version(jar):
    text = zipfile.ZipFile(jar).read('META-INF/MANIFEST.MF').decode()
    m = re.search(r'^Bundle-Version: *(\S+)', text, re.M)
    if not m:
        sys.exit(f'{jar}: no Bundle-Version')
    return m.group(1)


def host(src, dst, version):
    def change(name, data):
        if re.fullmatch(r'META-INF/[^/]+\.(SF|RSA|DSA|EC)', name):
            return None                    # the signature no longer applies
        if name == 'META-INF/MANIFEST.MF':
            # Main section only: the rest is per-file digests for that signature.
            main = data.decode().replace('\r\n', '\n').split('\n\n')[0]
            main, n = re.subn(r'(?m)^Bundle-Version: .*$', f'Bundle-Version: {version}', main)
            if n != 1:
                sys.exit(f'{src}: expected one Bundle-Version, found {n}')
            return (main + '\n\n').encode()
        return data
    rewrite(src, dst, change)


def selection(jar):
    version = manifest_version(jar)
    if tuple(int(x) for x in version.split('.')[:2]) >= FIXED_IN:
        print(f'    SWT {version} already draws text selections correctly')
        return
    found = zipfile.ZipFile(jar).read(LAYOUT).count(HUGE)
    if found != 1:
        sys.exit(f'expected one 0x7fffffff width in TextLayout, found {found}')
    rewrite(jar, jar, lambda n, d: d.replace(HUGE, SANE) if n == LAYOUT else d)
    print(f'    {os.path.basename(jar)}: text selection drawn on macOS 26.1 and later')


if __name__ == '__main__':
    a = sys.argv[1:]
    if len(a) == 4 and a[0] == 'host':
        host(*a[1:])
    elif len(a) == 2 and a[0] == 'selection':
        selection(a[1])
    else:
        sys.exit(__doc__)
