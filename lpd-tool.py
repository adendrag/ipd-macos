#!/usr/bin/env python3
"""Check and compare Infor process files (.lpd).

    lpd-tool.py check FILE...        find problems before you upload
    lpd-tool.py diff OLD NEW         compare two versions by what changed
    lpd-tool.py text FILE            print a process as plain, readable text
    lpd-tool.py git-setup [REPO]     make "git diff" in REPO show .lpd files readably

check exits 1 if any file has an error; diff exits 1 if the files differ.
Nothing here changes a .lpd file. Standard-library Python only.
"""
import collections, difflib, os, re, shlex, subprocess, sys
import xml.etree.ElementTree as ET
from urllib.parse import unquote_plus

# Where a node sits on the canvas. Moving one is not a change to the process.
LAYOUT = {'x', 'y', 'width', 'height'}


class Bad(Exception):
    pass


def load(path):
    try:
        with open(path, 'rb') as f:
            data = f.read()
    except OSError as e:
        raise Bad(f'cannot read: {e.strerror}')
    if not data.strip():
        raise Bad('the file is empty')
    try:
        root = ET.fromstring(data)
    except ET.ParseError as e:
        line, col = e.position
        lines = data.decode('utf-8', 'replace').splitlines()
        hint = ''
        if line <= 4 and any('<process' in l for l in lines[:line]):
            hint = ' (damage in the <process> tag is what the old Mac save bug caused; see docs/TECHNICAL.md)'
        raise Bad(f'not valid XML at line {line}, column {col}: {str(e).split(":")[0]}{hint}')
    if root.tag != 'process':
        raise Bad(f'not a process file: the root element is <{root.tag}>')
    return root


def activities(root):
    # A subprocess node nests whole objects, so only take the process's own nodes.
    return root.findall('./activities/activity')


def edges(root):
    return root.findall('./edges/edge')


def label(a):
    cap = a.get('caption')
    return f'{a.get("id")} "{cap}"' if cap and cap != a.get('id') else str(a.get('id'))


# ----------------------------------------------------------------- check ---

def check(path):
    """Return (errors, warnings)."""
    try:
        root = load(path)
    except Bad as e:
        return [str(e)], []
    err, warn = [], []
    acts, eds = activities(root), edges(root)

    pid = root.get('id') or ''
    name = os.path.splitext(os.path.basename(path))[0]
    if not pid:
        warn.append('the process has no id')
    elif '/' in pid or '\\' in pid:
        err.append(f'the process id is a file path: {pid}')
    elif pid != name:
        warn.append(f'the process id "{pid}" does not match the file name "{name}"')

    if not acts:
        err.append('the process has no nodes')
    ids = collections.Counter(a.get('id') for a in acts)
    for i, n in ids.items():
        if not i:
            err.append(f'{n} node(s) have no id')
        elif n > 1:
            err.append(f'{n} nodes share the id "{i}"')
    kinds = collections.Counter(a.get('activityType') for a in acts)
    for kind in ('START', 'END'):
        if acts and kinds[kind] == 0:
            err.append(f'there is no {kind.title()} node')
        elif kinds[kind] > 1:
            err.append(f'there are {kinds[kind]} {kind.title()} nodes')

    out, seen = collections.defaultdict(list), set()
    for e in eds:
        a, b = e.get('from'), e.get('to')
        for end in (a, b):
            if end not in ids:
                err.append(f'connection {e.get("id")} ({a} -> {b}) points at a missing node: {end}')
        # Two branches or two user actions may well lead to the same node.
        if e.get('edgeType') == 'NORMAL':
            if (a, b) in seen:
                warn.append(f'{a} -> {b} is connected twice')
            seen.add((a, b))
        out[a].append(b)

    starts = [a.get('id') for a in acts if a.get('activityType') == 'START']
    reached, todo = set(starts), list(starts)
    while todo:
        for b in out[todo.pop()]:
            if b not in reached:
                reached.add(b); todo.append(b)
    if starts:
        for a in acts:
            if a.get('id') and a.get('id') not in reached:
                warn.append(f'{label(a)} cannot be reached from Start')
    for a in acts:
        if a.get('id') and a.get('activityType') != 'END' and not out[a.get('id')]:
            warn.append(f'{label(a)} has no connection leading out of it')
    return err, warn


# ------------------------------------------------------------------ text ---

def value(node):
    text = node.text or ''
    # IPD stores typed-in text form-encoded; leave alone what does not decode.
    if re.search(r'%[0-9A-Fa-f]{2}|\+', text):
        try:
            text = unquote_plus(text, errors='strict')
        except UnicodeDecodeError:
            pass
    return text.replace('\r\n', '\n').replace('\r', '\n')


def flatten(node, prefix=''):
    """Yield (name, value) for the settings under a node, in file order."""
    counts = collections.Counter(c.tag for c in node)
    seen = collections.Counter()
    for c in node:
        if c.tag == 'anyData':
            name = prefix or 'value'
        else:
            seen[c.tag] += 1
            key = c.get('name') or c.get('id') or c.tag
            if c.tag not in ('prop',) and counts[c.tag] > 1:
                key = f'{key}[{seen[c.tag]}]'
            name = f'{prefix}.{key}' if prefix else key
        extra = {k: v for k, v in c.attrib.items() if k not in ('name', 'propType', 'className')}
        for k, v in extra.items():
            if k != 'id':
                yield f'{name}@{k}', v
        if len(c):
            yield from flatten(c, name)
        elif value(c).strip():
            yield name, value(c)


def settings(node, skip=()):
    """{name: value}, numbering repeats so nothing is silently merged."""
    result = {}
    for k, v in node.attrib.items():
        if k not in skip:
            result[k] = v
    for k, v in flatten(node):
        name, n = k, 1
        while name in result:
            n += 1
            name = f'{k}#{n}'
        result[name] = v
    return result


def process_settings(root):
    top = ET.Element('process', root.attrib)
    for c in root:
        if c.tag not in ('activities', 'edges'):
            top.append(c)
    return settings(top)


def node_settings(a):
    return settings(a, skip=LAYOUT | {'id', 'className'})


def edge_names(root):
    c = collections.Counter()
    for e in edges(root):
        kind = e.get('edgeType')
        c[f'{e.get("from")} -> {e.get("to")}' + ('' if kind in (None, 'NORMAL') else f' [{kind}]')] += 1
    return c


def show(name, val, pad='  '):
    lines = val.split('\n')
    if len(lines) == 1:
        return [f'{pad}{name}: {val}']
    return [f'{pad}{name}:'] + [f'{pad}  | {l.rstrip()}' for l in lines]


def text(root):
    out = [f'process {root.get("id")}']
    for k, v in process_settings(root).items():
        if k != 'id':
            out += show(k, v)
    # Sorted by id: IPD may reorder nodes when it saves.
    for a in sorted(activities(root), key=lambda a: a.get('id') or ''):
        out += ['', f'node {a.get("id")}']
        for k, v in node_settings(a).items():
            out += show(k, v)
    out += ['', 'connections']
    out += [f'  {name}' for name in sorted(edge_names(root).elements())]
    return out


# ------------------------------------------------------------------ diff ---

def changes(old, new):
    out = []
    for k in list(old) + [k for k in new if k not in old]:
        a, b = old.get(k), new.get(k)
        if a == b:
            continue
        if a is None:
            out += show(f'+ {k}', b, '    ')
        elif b is None:
            out += show(f'- {k}', a, '    ')
        elif '\n' in a or '\n' in b:
            out.append(f'    ~ {k}:')
            body = list(difflib.unified_diff(a.split('\n'), b.split('\n'), lineterm='', n=2))[2:]
            out += [f'        {l}' for l in body if not l.startswith('@@')]
        else:
            out += [f'    ~ {k}: {a}  =>  {b}']
    return out


def diff(old, new):
    out = []
    c = changes(process_settings(old), process_settings(new))
    if c:
        out += ['Process settings'] + c
    a = {x.get('id'): x for x in activities(old)}
    b = {x.get('id'): x for x in activities(new)}
    for i in b:
        if i not in a:
            out.append(f'Added node {label(b[i])} ({b[i].get("activityType")})')
    for i in a:
        if i not in b:
            out.append(f'Removed node {label(a[i])} ({a[i].get("activityType")})')
    moved = []
    for i in a:
        if i not in b:
            continue
        c = changes(node_settings(a[i]), node_settings(b[i]))
        if c:
            out += [f'Changed node {label(b[i])}'] + c
        if any(a[i].get(k) != b[i].get(k) for k in LAYOUT):
            moved.append(i)
    ea, eb = edge_names(old), edge_names(new)
    out += [f'Added connection {e}' for e in (eb - ea).elements()]
    out += [f'Removed connection {e}' for e in (ea - eb).elements()]
    if moved:
        out.append(f'Moved on the canvas: {", ".join(moved)}')
    return out


# ------------------------------------------------------------------- git ---

def git_setup(repo):
    def git(*args):
        return subprocess.run(['git', '-C', repo, *args], check=True, capture_output=True, text=True).stdout.strip()
    try:
        top = git('rev-parse', '--show-toplevel')
        git('config', 'diff.lpd.textconv', f'python3 {shlex.quote(os.path.abspath(__file__))} text')
    except (OSError, subprocess.CalledProcessError) as e:
        raise Bad((getattr(e, 'stderr', '') or str(e)).strip())
    attrs, rule = os.path.join(top, '.gitattributes'), '*.lpd diff=lpd'
    current = open(attrs).read() if os.path.exists(attrs) else ''
    if rule not in current.splitlines():
        with open(attrs, 'a') as f:
            f.write(('' if not current or current.endswith('\n') else '\n') + rule + '\n')
    print(f'git diff in {top} now shows .lpd files as readable text.')
    print('Commit .gitattributes to share the rule; each person runs git-setup once.')


def main(argv):
    if not argv or '-h' in argv or '--help' in argv:
        print(__doc__); return 0
    cmd, args = argv[0], argv[1:]
    if cmd == 'check' and args:
        failed = 0
        for p in args:
            err, warn = check(p)
            failed += bool(err)
            print(f'{p}: ' + ('OK' if not err and not warn else f'{len(err)} error(s), {len(warn)} warning(s)'))
            for m in err:
                print(f'  error: {m}')
            for m in warn:
                print(f'  warning: {m}')
        return 1 if failed else 0
    if cmd == 'diff' and len(args) == 2:
        out = diff(load(args[0]), load(args[1]))
        print('\n'.join(out) if out else 'No differences.')
        return 1 if out else 0
    if cmd == 'text' and len(args) == 1:
        try:
            print('\n'.join(text(load(args[0]))))
        except Bad:
            # git diff must still show something for a damaged file.
            try:
                with open(args[0], encoding='utf-8', errors='replace') as f:
                    sys.stdout.write(f.read())
            except OSError as e:
                raise Bad(f'cannot read {args[0]}: {e.strerror}')
        return 0
    if cmd == 'git-setup' and len(args) <= 1:
        git_setup(args[0] if args else '.'); return 0
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == '__main__':
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding='utf-8')
    try:
        sys.exit(main(sys.argv[1:]))
    except Bad as e:
        print(f'lpd-tool: {e}', file=sys.stderr)
        sys.exit(2)
    except BrokenPipeError:
        os.dup2(os.open(os.devnull, os.O_WRONLY), 1)
