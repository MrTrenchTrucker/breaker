"""Pins for deploy registry facts: the script count in the registry, the release row of the status
document, the compose names in the install header, the service key cites in the env example and
the card sentence about a web update whose health check fails.

Each pin has four tests: the real file passes, a control built from the real text passes, and two
broken samples, each one edit away from the control, are rejected. Nothing is built or run; every
check reads text from the tree.
"""
import copy
import json
import os
import re
import unittest

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..', '..', '..'))
DEPLOY_REL = 'server/modules/deploy'
SCRIPTS_REL = DEPLOY_REL + '/scripts'
TESTS_REL = 'tests/unit/server/deploy'
REGISTRY_REL = 'modules.toml'
STATUS_REL = 'docs/module-status.json'
INSTALL_REL = SCRIPTS_REL + '/install.sh'
ENV_REL = DEPLOY_REL + '/.env.example'
CARD_REL = DEPLOY_REL + '/AGENTS.md'
KEY_FILE_REL = ('server/modules/sync-api/src/main/kotlin/dev/breaker/server/'
                'syncapi/servicecheck/ServiceKeyFile.kt')

HELPER_SCRIPTS = ('deploy-common.sh',)
COUNT_RE = re.compile(r'public = "(\d+) command-line scripts under scripts/: (.*?), '
                      r'with the shared deploy-common\.sh helpers\.')
CITE_RE = re.compile(r'ServiceKeyFile\.kt:(\d+(?:, :\d+)*) \(([^)]*)\)')
COMPOSE_RE = re.compile(r'docker-compose[\w.-]*\.ya?ml')
CARD_SENTENCE = ('If the health check fails and no recovery runs, the new release keeps running with the '
                 'previous web key record, so the next update that changes the key list needs '
                 '--allow-web-key-change again. A first install whose health check fails records nothing.')


def read_text(rel):
    with open(os.path.join(REPO_ROOT, rel), 'r', encoding='utf-8') as handle:
        return handle.read()


def listing(rel):
    return sorted(os.listdir(os.path.join(REPO_ROOT, rel)))


def command_scripts():
    return [name for name in listing(SCRIPTS_REL)
            if name.endswith(('.sh', '.py')) and name not in HELPER_SCRIPTS]


def deploy_test_names():
    return [name for name in listing(TESTS_REL) if name.startswith('test_') and name.endswith('.py')]


def registry_problem(toml_text, scripts):
    found = COUNT_RE.findall(toml_text)
    if len(found) != 1:
        return 'modules.toml: the script count sentence is not found once'
    number, listed_text = found[0]
    if int(number) != len(scripts):
        return 'modules.toml: the sentence says %s scripts, the scripts folder holds %d' % (number, len(scripts))
    if sorted(re.split(r', | and ', listed_text)) != sorted(scripts):
        return 'modules.toml: the names listed are not the command-line scripts in scripts/'
    return None


def release_items(status):
    return [item for module in status['modules'] if module.get('name') == 'server_deploy'
            for item in module['items'] if 'release pipeline scripts' in item['item']]


def expected_release_names(scripts, tests):
    names = [name for name in scripts if re.search(r'web-manifest|make-manifest-key', name)]
    return names + [name for name in tests if re.search(r'web_manifest|make_manifest_key', name)]


def status_problem(status, expected):
    items = release_items(status)
    if len(items) != 1:
        return 'module-status.json: the release row is not found once'
    row = items[0]['item'] + ' ' + items[0]['evidence']
    for name in expected:
        if name not in row:
            return 'module-status.json: the release row does not list %s' % name
    return None


def with_release_evidence(status, evidence):
    fixed = copy.deepcopy(status)
    release_items(fixed)[0]['evidence'] = evidence
    return fixed


def compose_problem(install_text, present):
    for name in sorted(set(COMPOSE_RE.findall(install_text))):
        if name not in present:
            return 'install.sh names %s, which is not in the deploy module' % name
    return None


def declared_line(kotlin_lines, name):
    pattern = re.compile(r'\b(val|fun) ' + re.escape(name) + r'\b')
    for index, line in enumerate(kotlin_lines):
        if pattern.search(line):
            return index + 1
    return None


def rebuild_cite(numbers, names):
    return ('ServiceKeyFile.kt:' + numbers[0] + ''.join(', :' + number for number in numbers[1:])
            + ' (' + ', '.join(names) + ')')


def cite_problem(env_text, kotlin_lines):
    found = CITE_RE.search(env_text)
    if found is None:
        return '.env.example: no ServiceKeyFile.kt cite found'
    numbers = re.findall(r'\d+', found.group(1))
    names = found.group(2).split(', ')
    if len(numbers) != len(names):
        return '.env.example: the cite gives %d lines for %d names' % (len(numbers), len(names))
    for number, name in zip(numbers, names):
        index = int(number) - 1
        line = kotlin_lines[index] if 0 <= index < len(kotlin_lines) else ''
        if not re.search(r'\b(val|fun) ' + re.escape(name) + r'\b', line):
            return ('.env.example cites ServiceKeyFile.kt:%s for %s, a line that does not declare it'
                    % (number, name))
    return None


def card_problem(card_text):
    count = card_text.count(CARD_SENTENCE)
    if count != 1:
        return 'AGENTS.md: the web-update sentence appears %d times, not once' % count
    return None


class RegistryScriptCount(unittest.TestCase):
    """modules.toml: the count sentence for the deploy scripts matches the scripts folder."""

    def setUp(self):
        self.real = read_text(REGISTRY_REL)
        self.scripts = command_scripts()
        listed = ', '.join(self.scripts)
        self.control = COUNT_RE.sub(
            lambda m: 'public = "%s command-line scripts under scripts/: %s, '
                      'with the shared deploy-common.sh helpers.' % (len(self.scripts), listed),
            self.real, count=1)

    def test_real_registry_sentence_matches_the_scripts(self):
        self.assertIsNone(registry_problem(self.real, self.scripts))

    def test_a_correct_sentence_is_accepted(self):
        self.assertIsNone(registry_problem(self.control, self.scripts))

    def test_a_wrong_number_is_rejected(self):
        number = COUNT_RE.search(self.control).group(1)
        wrong = self.control.replace(number + ' command-line', str(len(self.scripts) - 1) + ' command-line', 1)
        self.assertNotEqual(wrong, self.control)
        self.assertTrue(registry_problem(wrong, self.scripts))

    def test_a_number_written_as_a_word_is_rejected(self):
        wrong = self.control.replace(str(len(self.scripts)) + ' command-line', 'Twenty-two command-line', 1)
        self.assertNotEqual(wrong, self.control)
        self.assertTrue(registry_problem(wrong, self.scripts))

    def test_a_dropped_name_is_rejected(self):
        wrong = self.control.replace(self.scripts[0] + ', ', '', 1)
        self.assertNotEqual(wrong, self.control)
        self.assertTrue(registry_problem(wrong, self.scripts))


class ReleaseStatusRow(unittest.TestCase):
    """docs/module-status.json: the release row lists every web-manifest and key script and its tests."""

    def setUp(self):
        self.status = json.loads(read_text(STATUS_REL))
        self.expected = expected_release_names(listing(SCRIPTS_REL), deploy_test_names())
        items = release_items(self.status)
        evidence = items[0]['evidence'] if len(items) == 1 else ''
        for name in self.expected:
            evidence = evidence.replace(name, '')
        self.control_evidence = evidence + ' ' + ' '.join(self.expected)

    def test_real_release_row_lists_every_web_and_key_script_and_test(self):
        self.assertIsNone(status_problem(self.status, self.expected))

    def test_a_row_naming_every_one_is_accepted(self):
        fixed = with_release_evidence(self.status, self.control_evidence)
        self.assertIsNone(status_problem(fixed, self.expected))

    def test_a_row_missing_its_first_name_is_rejected(self):
        wrong = self.control_evidence.replace(self.expected[0], '')
        self.assertNotEqual(wrong, self.control_evidence)
        self.assertTrue(status_problem(with_release_evidence(self.status, wrong), self.expected))

    def test_a_row_missing_its_last_name_is_rejected(self):
        wrong = self.control_evidence.replace(self.expected[-1], '')
        self.assertNotEqual(wrong, self.control_evidence)
        self.assertTrue(status_problem(with_release_evidence(self.status, wrong), self.expected))


class InstallComposeNames(unittest.TestCase):
    """install.sh: every compose file it names exists in the deploy module."""

    def setUp(self):
        self.real = read_text(INSTALL_REL)
        self.present = listing(DEPLOY_REL)
        self.control = self.real
        for name in set(COMPOSE_RE.findall(self.real)):
            if name not in self.present:
                self.control = self.control.replace(name, 'docker-compose.yml')

    def test_real_install_header_names_no_absent_compose_file(self):
        self.assertIsNone(compose_problem(self.real, self.present))

    def test_a_control_naming_only_present_files_is_accepted(self):
        self.assertIsNone(compose_problem(self.control, self.present))

    def test_an_absent_compose_name_is_rejected(self):
        wrong = self.control + '# docker-compose.training.yml\n'
        self.assertTrue(compose_problem(wrong, self.present))

    def test_a_renamed_compose_assignment_is_rejected(self):
        wrong = self.control.replace('deploy/docker-compose.yml"', 'deploy/docker-compose.yaml"', 1)
        self.assertNotEqual(wrong, self.control)
        self.assertTrue(compose_problem(wrong, self.present))


class ServiceKeyCites(unittest.TestCase):
    """.env.example: each cited ServiceKeyFile.kt line declares the rule the comment names."""

    def setUp(self):
        self.env = read_text(ENV_REL)
        self.lines = read_text(KEY_FILE_REL).split('\n')
        found = CITE_RE.search(self.env)
        self.names = found.group(2).split(', ') if found else []
        numbers = [str(declared_line(self.lines, name)) for name in self.names]
        self.control = CITE_RE.sub(lambda m: rebuild_cite(numbers, self.names), self.env, count=1)

    def test_real_cites_point_at_the_named_rules(self):
        self.assertIsNone(cite_problem(self.env, self.lines))

    def test_cites_at_the_declaring_lines_are_accepted(self):
        self.assertIsNone(cite_problem(self.control, self.lines))

    def test_a_cite_moved_by_one_line_is_rejected(self):
        found = CITE_RE.search(self.control)
        numbers = re.findall(r'\d+', found.group(1))
        numbers[1] = str(int(numbers[1]) + 1)
        wrong = CITE_RE.sub(lambda m: rebuild_cite(numbers, self.names), self.control, count=1)
        self.assertNotEqual(wrong, self.control)
        self.assertTrue(cite_problem(wrong, self.lines))

    def test_a_cite_naming_the_wrong_rule_is_rejected(self):
        found = CITE_RE.search(self.control)
        numbers = re.findall(r'\d+', found.group(1))
        names = list(self.names)
        names[-1] = 'readExisting'
        wrong = CITE_RE.sub(lambda m: rebuild_cite(numbers, names), self.control, count=1)
        self.assertNotEqual(wrong, self.control)
        self.assertTrue(cite_problem(wrong, self.lines))


class CardWebKeySentence(unittest.TestCase):
    """The deploy card carries the sentence about a failed health check after a web update, once."""

    def setUp(self):
        self.real = read_text(CARD_REL)
        self.control = self.real.replace(CARD_SENTENCE, '') + ' ' + CARD_SENTENCE

    def test_real_card_carries_the_sentence_once(self):
        self.assertIsNone(card_problem(self.real))

    def test_a_card_with_the_sentence_once_is_accepted(self):
        self.assertIsNone(card_problem(self.control))

    def test_a_changed_word_is_rejected(self):
        wrong = self.control.replace('previous web key record', 'prior web key record', 1)
        self.assertNotEqual(wrong, self.control)
        self.assertTrue(card_problem(wrong))

    def test_a_missing_sentence_is_rejected(self):
        wrong = self.control.replace(CARD_SENTENCE, '')
        self.assertNotEqual(wrong, self.control)
        self.assertTrue(card_problem(wrong))


if __name__ == '__main__':
    unittest.main()
