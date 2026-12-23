"""Run with: python3 -m unittest discover tests"""
import importlib.util, os, subprocess, sys, tempfile, unittest

TOOL = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'lpd-tool.py')
spec = importlib.util.spec_from_file_location('lpd_tool', TOOL)
lpd = importlib.util.module_from_spec(spec)
spec.loader.exec_module(lpd)


def node(kind, i, x=0, props=''):
    return f'<activity activityType="{kind}" caption="{i}" id="{i}" x="{x}" y="0">{props}</activity>'


def edge(a, b, kind='NORMAL', i=1):
    return f'<edge edgeType="{kind}" from="{a}" id="{i}" to="{b}"/>'


def prop(name, val):
    return f'<prop name="{name}" propType="SIMPLE"><anyData><![CDATA[{val}]]></anyData></prop>'


GOOD_NODES = node('START', 'Start') + node('ASSGN', 'A', props=prop('js', 'x+%3D+1%3B%0D%0Ay+%3D+2%3B')) + node('END', 'End')
GOOD_EDGES = edge('Start', 'A') + edge('A', 'End')


class LpdTool(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)

    def write(self, name, nodes=GOOD_NODES, edges=GOOD_EDGES, pid=None, raw=None):
        path = os.path.join(self.dir.name, name + '.lpd')
        with open(path, 'w') as f:
            f.write(raw if raw is not None else
                    f'<?xml version="1.0" encoding="UTF-8"?>\n<process id="{pid or name}" priority="0">'
                    f'<activities>{nodes}</activities><edges>{edges}</edges></process>')
        return path

    def test_good_file_is_clean(self):
        self.assertEqual(lpd.check(self.write('p')), ([], []))

    def test_structure_errors(self):
        err, _ = lpd.check(self.write('p', node('START', 'Start') + node('ASSGN', 'A') + node('ASSGN', 'A'),
                                      edge('Start', 'gone')))
        text = '\n'.join(err)
        for expected in ('share the id "A"', 'no End node', 'missing node: gone'):
            self.assertIn(expected, text)

    def test_unreachable_and_dead_end_nodes(self):
        _, warn = lpd.check(self.write('p', GOOD_NODES + node('ASSGN', 'Lost')))
        self.assertEqual(len(warn), 2)

    def test_two_branches_to_one_node_are_fine(self):
        e = edge('Start', 'A', 'BRANCH') * 2 + edge('A', 'End')
        self.assertEqual(lpd.check(self.write('p', edges=e)), ([], []))

    def test_file_damaged_by_the_old_mac_save_bug(self):
        err, _ = lpd.check(self.write('p', raw='<?xml version="1.0"?>\n<process id="/Users/me/prity="0">\n</process>'))
        self.assertIn('old Mac save bug', err[0])
        err, _ = lpd.check(self.write('q', pid='/Users/me/q'))
        self.assertIn('file path', err[0])

    def test_diff_reports_logic_and_groups_moves(self):
        old = lpd.load(self.write('p'))
        new = lpd.load(self.write('p2', pid='p', nodes=GOOD_NODES.replace('%3D+2', '%3D+3').replace(
            'id="Start" x="0"', 'id="Start" x="90"') + node('EMAIL', 'Mail'), edges=GOOD_EDGES + edge('A', 'Mail')))
        out = '\n'.join(lpd.diff(old, new))
        for expected in ('Added node Mail', '-y = 2;', '+y = 3;', 'Added connection A -> Mail',
                         'Moved on the canvas: Start'):
            self.assertIn(expected, out)
        self.assertNotIn('Changed node Start', out)
        self.assertEqual(lpd.diff(old, old), [])

    def test_repeated_settings_are_all_kept(self):
        root = lpd.load(self.write('p', node('START', 'Start', props=prop('v', '1') + prop('v', '2') + prop('v', '3'))))
        self.assertEqual([v for k, v in lpd.node_settings(lpd.activities(root)[0]).items() if k.startswith('v')],
                         ['1', '2', '3'])

    def test_git_setup_registers_a_working_textconv(self):
        subprocess.run(['git', 'init', '-q', self.dir.name], check=True)
        for _ in range(2):                                   # safe to repeat
            subprocess.run([sys.executable, TOOL, 'git-setup', self.dir.name], check=True, capture_output=True)
        with open(os.path.join(self.dir.name, '.gitattributes')) as f:
            self.assertEqual(f.read(), '*.lpd diff=lpd\n')
        command = subprocess.run(['git', '-C', self.dir.name, 'config', 'diff.lpd.textconv'],
                                 check=True, capture_output=True, text=True).stdout.strip()
        out = subprocess.run(f'{command} "{self.write("p")}"', shell=True, check=True, capture_output=True, text=True)
        self.assertIn('    | y = 2;', out.stdout)


if __name__ == '__main__':
    unittest.main()
