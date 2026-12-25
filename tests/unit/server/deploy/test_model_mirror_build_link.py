"""Pins for the build link: sync-api's installDist also builds the distribution of model-mirror.

The deploy scripts build the server on the host with one Gradle line that names three
modules, and the image of model-mirror copies a distribution that line does not name.
The link in sync-api's build file builds it. It cannot stand in the scripts: the
update.sh and rollback.sh of release 1.0.0 name the three modules alone and build this
release too, and this release's rollback.sh builds releases that have no such module,
where Gradle refuses the unknown name.

What is pinned:
- installDist of sync-api depends on installDist of model-mirror, in code, not in a comment;
- the Gradle line of install.sh, update.sh and rollback.sh names the three modules alone,
  and a comment above it says where the mirror is built;
- the link is for the build only: no project() edge, no entry in modules.toml, no use of
  the mirror's package in sync-api's sources.

Every test READS files; no Gradle runs here.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p 'test_model_mirror_build_link.py'
"""
import os
import re
import tomllib
import unittest

ROOT = os.path.normpath(os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    '..', '..', '..', '..',
))
BUILD_REL = 'server/modules/sync-api/build.gradle.kts'
SOURCES_REL = 'server/modules/sync-api/src'
SCRIPTS = ('install.sh', 'update.sh', 'rollback.sh')
MIRROR_TASK = ':server:modules:model-mirror:installDist'
MIRROR_PACKAGE = 'dev.breaker.server.modelmirror'
GRADLE_LINE = ('./gradlew :server:modules:sync-api:installDist :server:modules:whisper-server:installDist '
               ':server:modules:web-fe:assemble $training_task); then')
LINK_RE = re.compile(r'tasks\.named\("installDist"\)\s*\{\s*dependsOn\("%s"\)\s*\}' % re.escape(MIRROR_TASK))


def read(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8') as handle:
        return handle.read()


def script(name):
    return read('server/modules/deploy/scripts/' + name)


def code_of(build_text):
    """The build file without its comments; a // inside an https address stays."""
    return re.sub(r'(?m)(?:^|(?<=\s))//.*$', '', re.sub(r'(?s)/\*.*?\*/', '', build_text))


def link_problems(build_text):
    code = code_of(build_text)
    problems = []
    if len(LINK_RE.findall(code)) != 1:
        problems.append('link: installDist of sync-api must depend on %s' % MIRROR_TASK)
    if re.search(r'project\(\s*(?:path\s*=\s*)?":server:modules:model-mirror"', code):
        problems.append('edge: sync-api must not depend on the code of model-mirror')
    return problems


def script_problems(text):
    lines = text.splitlines()
    at = [n for n, line in enumerate(lines) if './gradlew ' in line and not line.lstrip().startswith('#')]
    if len(at) != 1 or not lines[at[0]].endswith(GRADLE_LINE):
        return ['line: the one Gradle line must name the three modules alone; got %r' % [lines[n] for n in at]]
    comment = ' '.join(line for line in lines[max(0, at[0] - 16):at[0]] if line.startswith('#'))
    if MIRROR_TASK not in comment or BUILD_REL not in comment:
        return ['comment: the lines above the Gradle line must say that %s builds %s' % (BUILD_REL, MIRROR_TASK)]
    return []


class BuildLink(unittest.TestCase):

    def test_installing_sync_api_builds_the_mirror_too(self):
        self.assertEqual([], link_problems(read(BUILD_REL)))

    def test_the_three_scripts_name_three_modules_and_say_where_the_mirror_is_built(self):
        for name in SCRIPTS:
            with self.subTest(script=name):
                self.assertEqual([], script_problems(script(name)))

    def test_sync_api_never_uses_the_mirrors_code(self):
        seen = 0
        for folder, _, names in os.walk(os.path.join(ROOT, SOURCES_REL)):
            for name in names:
                if name.endswith('.kt'):
                    seen += 1
                    rel = os.path.relpath(os.path.join(folder, name), ROOT)
                    self.assertNotIn(MIRROR_PACKAGE, read(rel), rel)
        self.assertGreater(seen, 20, 'the walk must see the sources')
        entry = tomllib.loads(read('modules.toml'))['module']['server_sync_api']
        self.assertNotIn('server_model_mirror', entry['depends_on'])


class PlantedFaults(unittest.TestCase):
    """Break the REAL text in memory; the named rule must report it."""

    def _rules(self, problems):
        return [line.partition(':')[0] for line in problems]

    def test_a_lost_or_wrong_link_is_reported(self):
        text = read(BUILD_REL)
        link = '    dependsOn("%s")\n' % MIRROR_TASK
        self.assertEqual(1, text.count(link))
        for planted in ('',
                        '    // dependsOn("%s")\n' % MIRROR_TASK,
                        '    /* dependsOn("%s") */\n' % MIRROR_TASK,
                        link.replace('model-mirror', 'whisper-server'),
                        link.replace(':installDist', ':assemble')):
            with self.subTest(planted=planted):
                self.assertEqual(['link'], self._rules(link_problems(text.replace(link, planted))))
        other = text.replace('tasks.named("installDist")', 'tasks.named("check")')
        self.assertNotEqual(text, other)
        self.assertEqual(['link'], self._rules(link_problems(other)))

    def test_a_code_dependency_is_reported(self):
        text = read(BUILD_REL)
        anchor = '    implementation(project(":shared:modules:api-contracts"))\n'
        self.assertEqual(1, text.count(anchor))
        planted = text.replace(anchor, anchor + '    implementation(project(":server:modules:model-mirror"))\n')
        self.assertEqual(['edge'], self._rules(link_problems(planted)))

    def test_a_script_that_names_the_mirror_or_drops_the_comment_is_reported(self):
        for name in SCRIPTS:
            text = script(name)
            named = text.replace(':assemble $training_task', ':assemble %s $training_task' % MIRROR_TASK)
            silent = '\n'.join(line for line in text.split('\n') if not (line.startswith('#') and MIRROR_TASK in line))
            with self.subTest(script=name):
                self.assertNotEqual(text, named)
                self.assertEqual(['line'], self._rules(script_problems(named)))
                self.assertNotEqual(text, silent)
                self.assertEqual(['comment'], self._rules(script_problems(silent)))


if __name__ == '__main__':
    unittest.main()
