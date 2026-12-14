"""Contract test for the `server/modules/whisper-server` module.

Generated as a stub: it pins the structural contract this module has with the
rest of the repository (registry entry, card, Gradle wiring, declared
dependencies) and leaves the behavioural contract to the tests added with the
module's own code.

The three pins below read the shared api-contracts spec, so a revert of either
contract edit lands here as a red failure. Assertion style matches contract_support.py.
"""
import glob
import os
import re
import sys
import unittest

import contract_support

ROOT = contract_support.ROOT
OPENAPI = os.path.join(ROOT, "shared/modules/api-contracts/openapi.yaml")
MAIN_SOURCE_REL = "server/modules/whisper-server/src/main/kotlin/dev/breaker/server/whisper/WhisperServer.kt"
ROUTES_SOURCE_REL = "server/modules/whisper-server/src/main/kotlin/dev/breaker/server/whisper/http/TranscriptionRoutes.kt"
WHISPER_MAIN_ROOT_REL = os.path.join("server", "modules", "whisper-server", "src", "main")

# One message per branch, used by the guard that reports it and by the control that fires it.
MISSING_HEALTH_HANDLER_MESSAGE = 'the routes source has no get("/health") handler'
FORWARDING_MEMBER_MESSAGE = "the /health handler body still writes the forwarding_to member"
FORWARDING_TO_MESSAGE = "%s still declares or uses the forwardingTo identifier"
SANITISE_FORWARDING_TO_MESSAGE = "%s still declares or uses the sanitiseForwardingTo identifier"

# (whole identifier, message template naming the file) pairs scanned in every main-source file.
GUARDED_IDENTIFIERS = (
    ("forwardingTo", FORWARDING_TO_MESSAGE),
    ("sanitiseForwardingTo", SANITISE_FORWARDING_TO_MESSAGE),
)
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "tools"))
import yaml_subset

# The shared Kotlin comment scanner, borrowed from app_sync_wiring_pins.py. Only the two
# helpers are bound into this module's namespace: a plain `from app_sync_wiring_pins import
# ...` would also bind AppSyncWiringPinsTest here, and unittest would then collect the
# android-app pins during THIS module's contract run.
import app_sync_wiring_pins

_scan_kotlin = app_sync_wiring_pins._scan_kotlin
_close_of = app_sync_wiring_pins._close_of


def _load_openapi():
    return yaml_subset.load(OPENAPI)


def _open_of(text, close_idx):
    """Index of the bracket that opens the one at `close_idx`, or -1.

    The backward mirror of app_sync_wiring_pins._close_of: same depth walk, scanned from
    `close_idx` toward the start of the text.
    """
    close_c = text[close_idx]
    open_c = {")": "(", "}": "{", "]": "["}[close_c]
    depth = 0
    for k in range(close_idx, -1, -1):
        if text[k] == close_c:
            depth += 1
        elif text[k] == open_c:
            depth -= 1
            if depth == 0:
                return k
    return -1


def _identifier_before(text, idx):
    """The identifier that ends immediately before `idx`, or "" when there is none."""
    end = idx
    start = end
    while start > 0 and (text[start - 1].isalnum() or text[start - 1] == "_"):
        start -= 1
    return text[start:end]


def _top_level_args(text):
    """Split an argument list on commas that are not nested in (), {} or []."""
    parts = []
    current = []
    depth = 0
    for ch in text:
        if ch in "({[":
            depth += 1
        elif ch in ")}]":
            depth -= 1
        if ch == "," and depth == 0:
            parts.append("".join(current))
            current = []
        else:
            current.append(ch)
    parts.append("".join(current))
    return [part for part in parts if part.strip()]


class ServerModulesWhisperServerContractTest(contract_support.ModuleContractTest):
    MODULE = "server_whisper"

    def test_404_reason_is_unknown_or_expired(self):
        """a GET on an unknown/expired job_id answers 404 reason "unknown or expired".

        The contract's 404 for /v1/jobs/{job_id} carries the one reason the server actually
        sends (TranscriptionRoutes.UNKNOWN_OR_EXPIRED), not the old "not_found"/"Job does not
        exist". The behaviour lives in the Kotlin route test; this pins the spec the client reads.
        """
        spec = _load_openapi()
        example = (
            spec["paths"]["/v1/jobs/{job_id}"]["get"]["responses"]["404"]
            ["content"]["application/json"]["example"]
        )
        assert example["error"] == "unknown or expired", (
            f"whisper-server contract: the job 404 reason must be 'unknown or expired', "
            f"but the spec says {example['error']!r}"
        )

    def test_job_id_example_is_a_real_value_not_the_placeholder(self):
        """the job_id example is a value the server really produces, not "job-12345".

        The server emits an opaque numeric-ish id (its SQLite row id), so the 202 example is a
        numeric string and never the old literal placeholder.
        """
        spec = _load_openapi()
        example = (
            spec["paths"]["/v1/audio/transcriptions"]["post"]["responses"]["202"]
            ["content"]["application/json"]["example"]
        )
        job_id = example["job_id"]
        assert job_id != "job-12345", (
            "whisper-server contract: the job_id example must not be the old 'job-12345' placeholder"
        )
        assert isinstance(job_id, str) and job_id.isdigit(), (
            f"whisper-server contract: the job_id example must be an opaque numeric-ish id string, "
            f"got {job_id!r}"
        )

    def test_job_id_parameter_is_documented_as_opaque(self):
        """the job_id path parameter is documented as opaque — echoed back, never parsed.

        The client treats job_id as an opaque token it echoes on the next GET; the contract says
        so on the parameter description.
        """
        spec = _load_openapi()
        params = spec["paths"]["/v1/jobs/{job_id}"]["get"]["parameters"]
        job_id_param = next(p for p in params if p["name"] == "job_id")
        description = job_id_param["description"].lower()
        assert "opaque" in description, (
            "whisper-server contract: the job_id parameter must say it is opaque"
        )
        assert "echo" in description and "unchanged" in description, (
            "whisper-server contract: the job_id parameter must say the client echoes it back unchanged"
        )

    def test_transcription_request_requires_only_the_file_part(self):
        """the transcription request schema requires only `file`; `model` and `language` are optional.

        whisper-server accepts a missing or blank `model` part and ignores it (the forwarder sends
        its configured downstream model), so the contract must not list `model` as required.
        """
        spec = _load_openapi()
        schema = (
            spec["paths"]["/v1/audio/transcriptions"]["post"]["requestBody"]["content"]
            ["multipart/form-data"]["schema"]
        )
        assert schema["required"] == ["file"], (
            f"whisper-server contract: only the file part is required, got {schema['required']!r}"
        )

    def test_job_accepted_job_id_is_a_string(self):
        """the enqueue answer carries job_id as a JSON string, the type the schema names.

        whisper-server writes the id quoted and the phone client reads a string, so the schema
        must not describe a number.
        """
        spec = _load_openapi()
        job_id = spec["components"]["schemas"]["JobAccepted"]["properties"]["job_id"]
        assert job_id["type"] == "string", (
            f"whisper-server contract: job_id must be a string, got {job_id['type']!r}"
        )

    def test_transcription_result_language_may_be_empty(self):
        """the done answer always carries language; it is the empty string when none was reported.

        The server writes the key on every done answer, so the contract field says when it is empty.
        """
        spec = _load_openapi()
        language = spec["components"]["schemas"]["TranscriptionResult"]["properties"]["language"]
        assert "empty when the service reported none" in language["description"], (
            "whisper-server contract: the language description must say it is empty when the "
            "service reported none"
        )


    def test_a_commented_out_gradle_edge_is_not_a_dependency(self):
        """`depends_on` is proven by a LIVE `project(":…")` edge, not by its text.

        The registry and the Gradle build are compared as sets; a commented-out edge still
        contains the text, so it used to satisfy the bijection while this module could not
        compile against the seal module.
        """
        text = '    // implementation(project(":shared:modules:seal"))\n'
        assert contract_support._project_dependencies_in(text) == set(), (
            "a commented-out project() edge must not count as a declared dependency"
        )

    def test_a_block_commented_out_gradle_edge_is_not_a_dependency(self):
        text = '/*\n    implementation(project(":shared:modules:seal"))\n*/\n'
        assert contract_support._project_dependencies_in(text) == set(), (
            "a block-commented project() edge must not count as a declared dependency"
        )

    def test_a_trailing_comment_leaves_the_live_edge_visible(self):
        text = '    implementation(project(":shared:modules:seal")) // moved here\n'
        assert contract_support._project_dependencies_in(text) == {":shared:modules:seal"}, (
            "stripping comments must not hide a live edge that merely carries a trailing comment"
        )

    def test_a_line_commented_out_settings_include_is_not_an_include(self):
        assert contract_support._settings_includes_in(
            'include(":shared")\n// include(":web-fe")\n'
        ) == {":shared"}, "a commented-out include must not count as one"

    def test_the_real_seal_edge_is_declared_by_this_build_file(self):
        """Green on the tip: the edge this module actually compiles against."""
        declared = contract_support._project_dependencies(
            os.path.join("server", "modules", "whisper-server", "build.gradle.kts")
        )
        assert ":shared:modules:seal" in declared, (
            f"whisper-server must wire the shared seal module with a live project() edge, "
            f"got {sorted(declared)}"
        )

    def _distribution_problems(self, build_text, source_text):
        """Empty list == the build file and the main source agree on a runnable distribution.

        The `mainClass.set(...)` must be the LIVE line inside the `application { ... }` block:
        the build file is COMMENT-SCANNED first (`_scan_kotlin(..., keep_strings=True)`), so a
        commented-out line cannot satisfy it, and the block is brace-matched, so a
        `mainClass.set(...)` in another block cannot satisfy it. Three distinct messages:
        no `application` block / no `mainClass` inside it / wrong value.
        """
        problems = []
        plugins = re.search(r"^plugins\s*\{(.*?)^\}", build_text, re.S | re.M)
        if not plugins or not re.search(r"(?m)^\s*application\s*$", plugins.group(1)):
            problems.append("the plugins block does not apply the bare `application` plugin")
        code = _scan_kotlin(build_text, keep_strings=True)
        app = re.search(r"(?m)^application\s*\{", code)
        if not app:
            problems.append("the build file has no `application { ... }` block")
            return problems
        brace = app.end() - 1
        close = _close_of(code, brace)
        block = code[brace + 1:close]
        main = re.search(r'mainClass\.set\(\s*"([^"]+)"\s*\)', block)
        if not main:
            problems.append("the application block declares no mainClass.set(...)")
            return problems
        package = re.search(r"(?m)^package\s+([\w.]+)\s*$", source_text)
        if not package:
            problems.append("the main source declares no package")
        else:
            stem = os.path.splitext(os.path.basename(MAIN_SOURCE_REL))[0]
            expected = package.group(1) + "." + stem + "Kt"
            if main.group(1) != expected:
                problems.append("mainClass is %r, source declares %r" % (main.group(1), expected))
        if not re.search(r"(?m)^fun\s+main\s*\(", source_text):
            problems.append("the main source has no top-level fun main(")
        if re.search(r"(?m)^@file:JvmName\(", source_text):
            problems.append("a @file:JvmName file's class is not <package>.<stem>Kt")
        return problems

    def _main_blocks_problems(self, source_text):
        """Empty list == main()'s last statement blocks on the worker job it launched.

        Reads the COMMENT-SCANNED source (`keep_strings=False`): every guard keys on
        identifiers and punctuation (`fun main(`, the seam's `join()`, `runBlocking`, the
        launch-bound job variable), so a log line or KDoc carrying the seam name cannot
        satisfy a guard and no guard reads a literal's content. G1/G2/G3 report and RETURN,
        so each one-edit control isolates its own guard; G4/G5/G6 accumulate.
        """
        problems = []
        code = _scan_kotlin(source_text, keep_strings=False)

        # G1: a top-level `fun main(` must exist.
        main_decl = re.search(r"(?m)^fun\s+main\s*\(", code)
        if not main_decl:
            problems.append("the main source has no top-level fun main(")
            return problems

        brace = code.find("{", main_decl.end())
        body = code[brace + 1:_close_of(code, brace)]

        # G2: main's body, rstripped, must end with a call's closing paren.
        tail = body.rstrip()
        if not tail.endswith(")"):
            problems.append(
                "main does not end with a call, so it can return while the service is up"
            )
            return problems
        close_idx = len(tail) - 1
        open_idx = _open_of(tail, close_idx)
        call_name = _identifier_before(tail, open_idx)

        # G3: that call's name must be declared `internal fun <name>(` in this file.
        decl = re.search(
            r"(?m)^internal\s+fun\s+" + re.escape(call_name) + r"\s*\(", code
        )
        if not decl:
            problems.append(
                "main's final call %s is not declared in this file as internal fun" % call_name
            )
            return problems

        # G4/G5: the seam's own body must join the worker job and block on it.
        seam_brace = code.find("{", decl.end())
        seam_body = code[seam_brace + 1:_close_of(code, seam_brace)]
        if "join()" not in seam_body:
            problems.append(
                "the block-until-shutdown seam %s does not join the worker job" % call_name
            )
        if "runBlocking" not in seam_body:
            problems.append(
                "the block-until-shutdown seam %s does not block (no runBlocking)" % call_name
            )

        # G6: main must pass exactly the launch-bound worker job variable to the seam.
        launch = re.search(r"(?m)^\s*val\s+(\w+)\s*=\s*[\w.]+\.launch\s*\{", body)
        parts = _top_level_args(tail[open_idx + 1:close_idx])
        if launch is None:
            problems.append(
                "main does not pass the worker job (%s) to %s"
                % ("<no launch-bound job>", call_name)
            )
        elif len(parts) != 1 or parts[0].strip() != launch.group(1):
            problems.append(
                "main does not pass the worker job (%s) to %s"
                % (launch.group(1), call_name)
            )
        return problems

    def _launch_body_problems(self, source_text):
        """Empty list == the launch block that binds the worker job really starts the worker.

        Reads the COMMENT-SCANNED source (`keep_strings=False`), like `_main_blocks_problems`:
        every guard keys on identifiers and punctuation, so a comment or string literal carrying
        `launch`/`run` cannot satisfy it. The worker job is the single argument of main's final
        call; the `val <job> = <scope>.launch { ... }` that binds that name is the one whose body
        must call `<worker>.run()`, with `<worker>` the identifier bound by `val <id> =
        QueueWorker(` in main. `QueueWorker.run()` takes NO argument today, so the required call
        is exactly `<worker>.run()`; if that call's arguments ever change, this pin is updated
        deliberately and the branch (b) message says so.
        """
        problems = []
        code = _scan_kotlin(source_text, keep_strings=False)

        main_decl = re.search(r"(?m)^fun\s+main\s*\(", code)
        if not main_decl:
            # The missing-main case is `_main_blocks_problems`'s G1; this pin reads main's body.
            return problems

        brace = code.find("{", main_decl.end())
        body = code[brace + 1:_close_of(code, brace)]

        # The worker job main passes to the seam: the single argument of main's final call.
        tail = body.rstrip()
        seam_job = None
        if tail.endswith(")"):
            close_idx = len(tail) - 1
            open_idx = _open_of(tail, close_idx)
            parts = _top_level_args(tail[open_idx + 1:close_idx])
            if len(parts) == 1:
                seam_job = parts[0].strip()

        # Every `val <job> = <scope>.launch { ... }` in main, with its brace-matched body.
        launches = []
        for m in re.finditer(r"(?m)^[ \t]*val\s+(\w+)\s*=\s*[\w.]+\.launch\s*\{", body):
            open_idx = m.end() - 1
            close_idx = _close_of(body, open_idx)
            launches.append((m.group(1), body[open_idx + 1:close_idx]))

        target = next((block for name, block in launches if name == seam_job), None)
        if target is None:
            problems.append(
                "no launch block binds the worker job (%s) that main passes to the seam"
                % (seam_job or "<none>")
            )
            return problems

        built = re.findall(r"(?m)^[ \t]*val\s+(\w+)\s*=\s*QueueWorker\s*\(", body)
        expected = built[0] if built else "<worker>"
        receivers = re.findall(r"\b(\w+)\.run\s*\(\s*\)", target)
        if not receivers:
            problems.append(
                "the launch block that binds the worker job (%s) contains no %s.run() call: "
                "QueueWorker.run() takes no argument today, so the required call is exactly "
                "%s.run(); if that call's arguments change, this pin must be updated "
                "deliberately" % (seam_job, expected, expected)
            )
            return problems
        if not any(r in built for r in receivers):
            problems.append(
                "the run call inside the launch block that binds the worker job (%s) targets "
                "%s, which main does not bind with `val %s = QueueWorker(`"
                % (seam_job, receivers[0], receivers[0])
            )
        return problems

    def test_the_real_build_and_source_agree(self):
        """The build file and the main source agree on a runnable distribution."""
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            build_text = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            source_text = fh.read()
        problems = self._distribution_problems(build_text, source_text)
        assert problems == [], (
            "whisper-server contract: the build file and the main source must agree on a "
            "runnable distribution, got %r" % (problems,)
        )

    def test_a_build_without_the_application_plugin_fails_the_check(self):
        """Removing only the application plugin line fails the check for that reason."""
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_build.replace("    application\n", "", 1)
        assert sample != real_build, "the no-plugin sample must differ from the real build file"
        problems = self._distribution_problems(sample, real_source)
        assert "the plugins block does not apply the bare `application` plugin" in problems, (
            "whisper-server contract: a build file without the application plugin must be "
            "reported for the missing plugin, got %r" % (problems,)
        )

    def test_a_build_without_a_main_class_fails_the_check(self):
        """Removing only the mainClass line fails the check for that reason."""
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_build.replace('    mainClass.set("dev.breaker.server.whisper.WhisperServerKt")', "", 1)
        assert sample != real_build, "the no-mainClass sample must differ from the real build file"
        problems = self._distribution_problems(sample, real_source)
        assert "the application block declares no mainClass.set(...)" in problems, (
            "whisper-server contract: a build file without a mainClass must be reported for the "
            "missing mainClass, got %r" % (problems,)
        )

    def test_a_main_class_outside_the_application_block_fails_the_check(self):
        """Moving only the mainClass line into the dependencies block fails for that reason.

        The search is scoped to the brace-matched `application { ... }` block, so a
        `mainClass.set(...)` in another block must not satisfy it.
        """
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_build.replace(
            "application {\n"
            '    mainClass.set("dev.breaker.server.whisper.WhisperServerKt")\n'
            "}\n"
            "\n"
            "dependencies {",
            "application {\n"
            "}\n"
            "\n"
            "dependencies {\n"
            '    mainClass.set("dev.breaker.server.whisper.WhisperServerKt")',
            1,
        )
        assert sample != real_build, "the moved-mainClass sample must differ from the real build file"
        problems = self._distribution_problems(sample, real_source)
        assert "the application block declares no mainClass.set(...)" in problems, (
            "whisper-server contract: a mainClass outside the application block must be reported "
            "as missing from it, got %r" % (problems,)
        )

    def test_a_commented_out_main_class_fails_the_check(self):
        """Commenting only the mainClass line fails for that reason.

        The build file is comment-scanned before the search, so a commented-out
        `mainClass.set(...)` cannot satisfy it.
        """
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_build.replace(
            '    mainClass.set("dev.breaker.server.whisper.WhisperServerKt")\n',
            '    // mainClass.set("dev.breaker.server.whisper.WhisperServerKt")\n',
            1,
        )
        assert sample != real_build, "the commented-mainClass sample must differ from the real build file"
        problems = self._distribution_problems(sample, real_source)
        assert "the application block declares no mainClass.set(...)" in problems, (
            "whisper-server contract: a commented-out mainClass must be reported as missing, "
            "got %r" % (problems,)
        )

    def test_a_renamed_application_block_fails_the_check(self):
        """Renaming only `application {` fails for that reason (no application block)."""
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_build.replace("application {\n", "applicationX {\n", 1)
        assert sample != real_build, "the renamed-block sample must differ from the real build file"
        problems = self._distribution_problems(sample, real_source)
        assert "the build file has no `application { ... }` block" in problems, (
            "whisper-server contract: a build file with no `application { ... }` block must be "
            "reported, got %r" % (problems,)
        )

    def test_a_commented_main_class_inside_the_block_does_not_count(self):
        """A `mainClass.set(` in a comment inside the application block must not count.

        The comment is the only `mainClass.set(` inside the block and carries a DIFFERENT
        value, so a scanner that did not strip it would report the wrong-value branch
        instead of the missing-mainClass branch.
        """
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_build.replace(
            "application {\n"
            '    mainClass.set("dev.breaker.server.whisper.WhisperServerKt")\n'
            "}",
            "application {\n"
            '    // mainClass.set("dev.breaker.server.whisper.WhisperServerKtx")\n'
            "}",
            1,
        )
        assert sample != real_build, "the commented-value sample must differ from the real build file"
        problems = self._distribution_problems(sample, real_source)
        assert "the application block declares no mainClass.set(...)" in problems, (
            "whisper-server contract: a commented mainClass inside the application block must "
            "not count as the mainClass, got %r" % (problems,)
        )

    def test_a_source_without_a_package_fails_the_check(self):
        """Removing only the package line fails the check for that reason."""
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_source.replace("package dev.breaker.server.whisper\n", "", 1)
        assert sample != real_source, "the no-package sample must differ from the real source"
        problems = self._distribution_problems(real_build, sample)
        assert "the main source declares no package" in problems, (
            "whisper-server contract: a source without a package must be reported for the missing "
            "package, got %r" % (problems,)
        )

    def test_a_wrong_main_class_fails_the_check(self):
        """Changing only the mainClass last segment fails the check for that reason."""
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_build.replace(
            'mainClass.set("dev.breaker.server.whisper.WhisperServerKt")',
            'mainClass.set("dev.breaker.server.whisper.WhisperServerKtx")',
            1,
        )
        assert sample != real_build, "the wrong-mainClass sample must differ from the real build file"
        problems = self._distribution_problems(sample, real_source)
        assert (
            "mainClass is 'dev.breaker.server.whisper.WhisperServerKtx', "
            "source declares 'dev.breaker.server.whisper.WhisperServerKt'"
        ) in " ".join(problems), (
            "whisper-server contract: a wrong mainClass must be reported as a mismatch, got %r" % (problems,)
        )

    def test_a_source_without_a_top_level_main_fails_the_check(self):
        """Removing only the top-level main fails the check for that reason."""
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_source.replace("fun main() {", "fun mainRemoved() {", 1)
        assert sample != real_source, "the no-main sample must differ from the real source"
        problems = self._distribution_problems(real_build, sample)
        assert "the main source has no top-level fun main(" in problems, (
            "whisper-server contract: a source without a top-level main must be reported, got %r" % (problems,)
        )

    def test_a_renamed_package_source_is_not_hard_coded(self):
        """A source with a different package fails the check, so the class name is derived."""
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_source.replace(
            "package dev.breaker.server.whisper\n",
            "package dev.breaker.server.whisperx\n",
            1,
        )
        assert sample != real_source, "the renamed-package sample must differ from the real source"
        problems = self._distribution_problems(real_build, sample)
        assert (
            "mainClass is 'dev.breaker.server.whisper.WhisperServerKt', "
            "source declares 'dev.breaker.server.whisperx.WhisperServerKt'"
        ) in " ".join(problems), (
            "whisper-server contract: a renamed package must be reported as a mismatch, got %r" % (problems,)
        )

    def test_a_JvmName_source_fails_the_check(self):
        """A source carrying @file:JvmName fails the check for that reason."""
        with open(os.path.join(ROOT, "server", "modules", "whisper-server", "build.gradle.kts"), encoding="utf-8") as fh:
            real_build = fh.read()
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            real_source = fh.read()
        sample = real_source.replace(
            "package dev.breaker.server.whisper\n",
            '@file:JvmName("WhisperServer")\npackage dev.breaker.server.whisper\n',
            1,
        )
        assert sample != real_source, "the JvmName sample must differ from the real source"
        assert sample.count("@file:JvmName") == 1, (
            "the JvmName control must add exactly one @file:JvmName line, so it cannot be "
            "re-applied to a source that already carries one"
        )
        problems = self._distribution_problems(real_build, sample)
        assert "a @file:JvmName file's class is not" in " ".join(problems), (
            "whisper-server contract: a @file:JvmName source must be reported, got %r" % (problems,)
        )

    def _real_source(self):
        with open(os.path.join(ROOT, MAIN_SOURCE_REL), encoding="utf-8") as fh:
            return fh.read()

    def test_the_real_main_blocks_on_the_worker_job(self):
        """Green on the tip: main()'s last statement is the blocking seam call."""
        problems = self._main_blocks_problems(self._real_source())
        assert problems == [], (
            "whisper-server contract: main must end by blocking on the worker job, "
            "got %r" % (problems,)
        )

    def test_a_renamed_main_fails_the_block_check(self):
        """Removing only the top-level `fun main(` fails for that reason (G1)."""
        real_source = self._real_source()
        sample = real_source.replace("fun main() {", "fun mainX() {", 1)
        assert sample != real_source, "the renamed-main sample must differ from the real source"
        problems = self._main_blocks_problems(sample)
        assert "the main source has no top-level fun main(" in problems, (
            "whisper-server contract: a main that is not top-level `fun main(` must be "
            "reported, got %r" % (problems,)
        )

    def test_a_main_whose_last_statement_is_not_a_call_fails_the_block_check(self):
        """Deleting only the seam call leaves main falling off the end (G2)."""
        real_source = self._real_source()
        sample = real_source.replace("    blockUntilShutdown(workerJob)\n", "", 1)
        assert sample != real_source, "the fallen-off-main sample must differ from the real source"
        problems = self._main_blocks_problems(sample)
        assert (
            "main does not end with a call, so it can return while the service is up" in problems
        ), "whisper-server contract: a main that does not end in a call must be reported, got %r" % (
            problems,
        )

    def test_an_undeclared_seam_name_fails_the_block_check(self):
        """Renaming only the declaration leaves the final call undeclared (G3)."""
        real_source = self._real_source()
        sample = real_source.replace(
            "internal fun blockUntilShutdown(", "internal fun blockUntilShutdownX(", 1
        )
        assert sample != real_source, "the renamed-seam sample must differ from the real source"
        problems = self._main_blocks_problems(sample)
        assert (
            "main's final call blockUntilShutdown is not declared in this file as internal fun"
            in problems
        ), "whisper-server contract: an undeclared seam name must be reported, got %r" % (problems,)

    def test_a_seam_that_does_not_join_fails_the_block_check(self):
        """Replacing only the seam's `workerJob.join()` with `workerJob.cancel()` fails (G4).

        The `old` string is the whole seam expression, not bare `workerJob.join()`: bare
        `workerJob.join()` also occurs in WhisperShutdown.run(), so it is not unique in the
        tree. Both forms describe the same one-edit neutralisation of the seam.
        """
        real_source = self._real_source()
        sample = real_source.replace(
            "runBlocking { workerJob.join() }", "runBlocking { workerJob.cancel() }", 1
        )
        assert sample != real_source, "the non-joining seam sample must differ from the real source"
        problems = self._main_blocks_problems(sample)
        assert (
            "the block-until-shutdown seam blockUntilShutdown does not join the worker job"
            in problems
        ), "whisper-server contract: a seam that does not join must be reported, got %r" % (problems,)

    def test_a_seam_that_does_not_block_fails_the_block_check(self):
        """Dropping only `runBlocking` from the seam body fails for that reason (G5)."""
        real_source = self._real_source()
        sample = real_source.replace(
            "    runBlocking { workerJob.join() }", "    { workerJob.join() }", 1
        )
        assert sample != real_source, "the non-blocking seam sample must differ from the real source"
        problems = self._main_blocks_problems(sample)
        assert (
            "the block-until-shutdown seam blockUntilShutdown does not block (no runBlocking)"
            in problems
        ), "whisper-server contract: a seam that does not block must be reported, got %r" % (problems,)

    def test_a_main_that_passes_the_wrong_argument_fails_the_block_check(self):
        """Passing `api` instead of the launch-bound job variable fails (G6)."""
        real_source = self._real_source()
        sample = real_source.replace(
            "blockUntilShutdown(workerJob)", "blockUntilShutdown(api)", 1
        )
        assert sample != real_source, "the wrong-argument sample must differ from the real source"
        problems = self._main_blocks_problems(sample)
        assert (
            "main does not pass the worker job (workerJob) to blockUntilShutdown" in problems
        ), "whisper-server contract: passing anything but the worker job must be reported, got %r" % (
            problems,
        )

    def test_a_main_without_a_launch_bound_job_fails_the_block_check(self):
        """Removing only the `val workerJob = ` binding fails the G6 `launch is None` branch.

        That branch appends its own placeholder message (`<no launch-bound job>`); the
        expected string is built by concatenation and pinned whole so the wrong-argument
        branch's message (which names the real `workerJob`) cannot satisfy it.
        """
        real_source = self._real_source()
        sample = real_source.replace(
            "    val workerJob = workerScope.launch {", "    workerScope.launch {", 1
        )
        assert sample != real_source, "the no-binding sample must differ from the real source"
        problems = self._main_blocks_problems(sample)
        expected = (
            "main does not pass the worker job ("
            + "<"
            + "no launch-bound job"
            + ">"
            + ") to blockUntilShutdown"
        )
        assert expected in problems, (
            "whisper-server contract: a main with no launch-bound job must be reported with "
            "the placeholder message, got %r" % (problems,)
        )

    def _purge_launch_problems(self, source_text):
        """Empty list == main runs the purge loop as a child of the worker job.

        The finished-row purge (PurgeLoop) must really run: main binds it with
        `val <id> = buildPurgeLoop(` and starts `<scope>.launch(<job>) { <id>.run() }`, with
        `<job>` the worker job main passes to blockUntilShutdown. As a child of the worker job it
        is stopped by the shutdown that cancels and joins that job.
        Reads the comment-scanned source, like the other main pins.
        """
        problems = []
        code = _scan_kotlin(source_text, keep_strings=False)
        main_decl = re.search(r"(?m)^fun\s+main\s*\(", code)
        if not main_decl:
            return ["the main source has no top-level fun main("]
        brace = code.find("{", main_decl.end())
        body = code[brace + 1:_close_of(code, brace)]

        built = re.findall(r"(?m)^[ \t]*val\s+(\w+)\s*=\s*buildPurgeLoop\s*\(", body)
        if not built:
            problems.append("main does not build its purge loop with `val <id> = buildPurgeLoop(`")
            return problems

        tail = body.rstrip()
        seam_job = None
        if tail.endswith(")"):
            close_idx = len(tail) - 1
            open_idx = _open_of(tail, close_idx)
            parts = _top_level_args(tail[open_idx + 1:close_idx])
            if len(parts) == 1:
                seam_job = parts[0].strip()
        # The purge must be a child of that worker job: `<scope>.launch(<job>) { <id>.run() }`.
        children = []
        for m in re.finditer(r"[\w.]+\.launch\s*\(\s*(\w+)\s*\)\s*\{", body):
            open_idx = m.end() - 1
            children.append((m.group(1), body[open_idx + 1:_close_of(body, open_idx)]))
        runs = [
            block for parent, block in children
            if parent == seam_job and any(r in built for r in re.findall(r"\b(\w+)\.run\s*\(\s*\)", block))
        ]
        if not runs:
            problems.append(
                "main starts no `<scope>.launch(%s) { %s.run() }`: the purge loop never runs as a "
                "child of the worker job" % (seam_job, built[0])
            )
        return problems

    def test_the_real_main_runs_the_purge_loop_in_the_worker_job(self):
        """Green on the tip: main builds the purge loop and runs it inside the worker job."""
        problems = self._purge_launch_problems(self._real_source())
        assert problems == [], (
            "whisper-server contract: main must run the purge loop inside the worker job, "
            "got %r" % (problems,)
        )

    def test_a_main_that_never_runs_the_purge_loop_fails_the_purge_check(self):
        """Removing only the purge loop's run call is reported."""
        real_source = self._real_source()
        sample = real_source.replace("workerScope.launch(workerJob) { purgeLoop.run() }", "", 1)
        assert sample != real_source, "the no-purge sample must differ from the real source"
        problems = self._purge_launch_problems(sample)
        assert any("the purge loop never runs" in p for p in problems), (
            "whisper-server contract: a main that never runs the purge loop must be reported, "
            "got %r" % (problems,)
        )

    def test_a_purge_loop_outside_the_worker_job_fails_the_purge_check(self):
        """A purge launched with no parent (not a child of the worker job) is reported."""
        real_source = self._real_source()
        sample = real_source.replace(
            "workerScope.launch(workerJob) { purgeLoop.run() }", "workerScope.launch { purgeLoop.run() }", 1
        )
        assert sample != real_source, "the orphan-purge sample must differ from the real source"
        problems = self._purge_launch_problems(sample)
        assert any("child of the worker job" in p for p in problems), (
            "whisper-server contract: a purge that is not a child of the worker job must be "
            "reported, got %r" % (problems,)
        )

    def test_a_main_that_never_builds_the_purge_loop_fails_the_purge_check(self):
        """Renaming the builder call is reported: only buildPurgeLoop wires the real purge."""
        real_source = self._real_source()
        sample = real_source.replace("= buildPurgeLoop(", "= PurgeLoop(", 1)
        assert sample != real_source, "the no-build sample must differ from the real source"
        problems = self._purge_launch_problems(sample)
        assert problems == ["main does not build its purge loop with `val <id> = buildPurgeLoop(`"], (
            "whisper-server contract: a main that does not build the purge loop must be "
            "reported, got %r" % (problems,)
        )

    def test_the_real_main_starts_the_worker_in_the_launch_block(self):
        """Green on the tip: the launch block that binds the worker job calls worker.run()."""
        problems = self._launch_body_problems(self._real_source())
        assert problems == [], (
            "whisper-server contract: the launch block that binds the worker job must call "
            "worker.run(), got %r" % (problems,)
        )

    def test_an_emptied_launch_block_fails_the_launch_check(self):
        """Removing only the run call from the launch block fails for that reason (b)."""
        real_source = self._real_source()
        sample = real_source.replace("        worker.run()\n", "", 1)
        assert sample != real_source, "the emptied-block sample must differ from the real source"
        problems = self._launch_body_problems(sample)
        assert (
            "the launch block that binds the worker job (workerJob) contains no worker.run() "
            "call: QueueWorker.run() takes no argument today, so the required call is exactly "
            "worker.run(); if that call's arguments change, this pin must be updated deliberately"
            in problems
        ), "whisper-server contract: an emptied launch block must be reported, got %r" % (problems,)

    def test_a_renamed_run_call_fails_the_launch_check(self):
        """Renaming only the run call fails for that reason (b)."""
        real_source = self._real_source()
        sample = real_source.replace("worker.run()", "worker.runX()", 1)
        assert sample != real_source, "the renamed-run sample must differ from the real source"
        problems = self._launch_body_problems(sample)
        assert (
            "the launch block that binds the worker job (workerJob) contains no worker.run() "
            "call: QueueWorker.run() takes no argument today, so the required call is exactly "
            "worker.run(); if that call's arguments change, this pin must be updated deliberately"
            in problems
        ), "whisper-server contract: a renamed run call must be reported, got %r" % (problems,)

    def test_a_run_call_moved_out_of_the_launch_block_fails_the_launch_check(self):
        """Moving only the run call outside the launch block fails for that reason (b)."""
        real_source = self._real_source()
        sample = real_source.replace(
            "    val workerJob = workerScope.launch {\n        worker.run()\n    }\n",
            "    val workerJob = workerScope.launch {\n    }\n    worker.run()\n",
            1,
        )
        assert sample != real_source, "the moved-run sample must differ from the real source"
        problems = self._launch_body_problems(sample)
        assert (
            "the launch block that binds the worker job (workerJob) contains no worker.run() "
            "call: QueueWorker.run() takes no argument today, so the required call is exactly "
            "worker.run(); if that call's arguments change, this pin must be updated deliberately"
            in problems
        ), "whisper-server contract: a run call outside the launch block must be reported, got %r" % (
            problems,
        )

    def test_a_renamed_worker_binding_fails_the_launch_check(self):
        """Renaming only the built worker binding fails for that reason (c)."""
        real_source = self._real_source()
        sample = real_source.replace("val worker = QueueWorker(", "val workerX = QueueWorker(", 1)
        assert sample != real_source, "the renamed-worker sample must differ from the real source"
        problems = self._launch_body_problems(sample)
        assert (
            "the run call inside the launch block that binds the worker job (workerJob) targets "
            "worker, which main does not bind with `val worker = QueueWorker(`"
            in problems
        ), "whisper-server contract: a run call on a non-built receiver must be reported, got %r" % (
            problems,
        )

    def test_a_second_launch_block_does_not_satisfy_the_launch_check(self):
        """A second launch block calling worker.run() does not satisfy the pin (b).

        The seam-bound block is emptied and a second launch block elsewhere in main calls
        worker.run(): the call must be in THE block that binds the job main passes to the seam,
        not just anywhere in main.
        """
        real_source = self._real_source()
        sample = real_source.replace(
            "    val workerJob = workerScope.launch {\n        worker.run()\n    }\n",
            "    val workerJob = workerScope.launch {\n    }\n"
            "    val secondJob = workerScope.launch {\n        worker.run()\n    }\n",
            1,
        )
        assert sample != real_source, "the second-launch sample must differ from the real source"
        problems = self._launch_body_problems(sample)
        assert (
            "the launch block that binds the worker job (workerJob) contains no worker.run() "
            "call: QueueWorker.run() takes no argument today, so the required call is exactly "
            "worker.run(); if that call's arguments change, this pin must be updated deliberately"
            in problems
        ), "whisper-server contract: a run call in a second launch block must not satisfy the pin, got %r" % (
            problems,
        )

    def test_a_main_with_no_launch_bound_job_fails_the_launch_check(self):
        """Removing only the `val workerJob = ` binding fails for that reason (a)."""
        real_source = self._real_source()
        sample = real_source.replace(
            "    val workerJob = workerScope.launch {", "    workerScope.launch {", 1
        )
        assert sample != real_source, "the no-binding sample must differ from the real source"
        problems = self._launch_body_problems(sample)
        assert (
            "no launch block binds the worker job (workerJob) that main passes to the seam"
            in problems
        ), "whisper-server contract: a main with no launch-bound job must be reported, got %r" % (
            problems,
        )

    def _read_source(self, rel):
        with open(os.path.join(ROOT, rel), encoding="utf-8") as fh:
            return fh.read()

    def _real_routes_source(self):
        return self._read_source(ROUTES_SOURCE_REL)

    def _whisper_main_sources(self):
        """Every `.kt` file under `src/main`, as sorted repo-relative paths."""
        root = os.path.join(ROOT, WHISPER_MAIN_ROOT_REL)
        return sorted(
            os.path.relpath(path, ROOT)
            for path in glob.glob(os.path.join(root, "**", "*.kt"), recursive=True)
        )

    def _whisper_main_source_map(self):
        """{repo-relative path: text} for every main-source file, sorted by path."""
        return {rel: self._read_source(rel) for rel in self._whisper_main_sources()}

    def _health_body_problems(self, source_text):
        """Empty list == the `/health` handler body writes no `forwarding_to` member.

        Reads the COMMENT-SCANNED source with string literals KEPT
        (`_scan_kotlin(..., keep_strings=True)`): the member name lives inside the JSON
        string the handler responds with, so a scan that reduces literals to a marker
        hides it (and hides the `get("/health")` route path used to find the handler).
        Comments are still stripped, so a commented-out `forwarding_to` cannot satisfy
        the pin. The body is brace-matched with `_close_of`, so a `get("/health")` in
        another route or a comment cannot be read.
        """
        code = _scan_kotlin(source_text, keep_strings=True)
        decl = re.search(r'(?m)^[ \t]*get\("/health"\)', code)
        if not decl:
            return [MISSING_HEALTH_HANDLER_MESSAGE]
        brace = code.find("{", decl.end())
        body = code[brace + 1:_close_of(code, brace)]
        if "forwarding_to" in body:
            return [FORWARDING_MEMBER_MESSAGE]
        return []

    def _identifier_problems(self, sources):
        """Empty list == no (file, identifier) pair carries a guarded identifier.

        `sources` maps a repo-relative path to its text. Each text is COMMENT-SCANNED
        with string literals REDUCED to a marker (`_scan_kotlin(..., keep_strings=False)`),
        so only real identifiers remain: a string literal that merely contains the text is
        not the identifier, and a comment mention cannot satisfy the pin. Every identifier
        is matched as a WHOLE identifier, and each message names its file. Accumulating
        here (rather than returning on the first hit) keeps every offending file visible.
        """
        problems = []
        for rel, text in sources.items():
            code = _scan_kotlin(text, keep_strings=False)
            for identifier, message in GUARDED_IDENTIFIERS:
                pattern = r"(?<![A-Za-z0-9_])" + re.escape(identifier) + r"(?![A-Za-z0-9_])"
                if re.search(pattern, code):
                    problems.append(message % os.path.basename(rel))
        return problems

    def test_health_route_has_no_forwarding_to_member(self):
        """The `/health` handler body writes no `forwarding_to` member.

        Red on the unchanged base: the route still answers
        `{"status":"ok","forwarding_to":...,"uptime":...}`. Green once the source fix
        lands and drops the member; `status` and `uptime` stay.
        """
        problems = self._health_body_problems(self._real_routes_source())
        assert problems == [], (
            "whisper-server contract: the /health handler body must not write the "
            "forwarding_to member, got %r" % (problems,)
        )

    def test_whisper_main_sources_have_no_forwarding_identifiers(self):
        """No main-source file of the module declares or uses the forwarding identifiers.

        Red on the unchanged base: `forwardingTo` is declared in TranscriptionRoutes.kt,
        TranscriptionApi.kt and WhisperServer.kt, and `sanitiseForwardingTo` in
        WhisperServer.kt. Green once the source fix removes the whole chain. The scan
        covers every `.kt` file under `src/main`, so a leftover in any of them is
        reported by file name.
        """
        problems = self._identifier_problems(self._whisper_main_source_map())
        assert problems == [], (
            "whisper-server contract: no main-source file of the module may declare or "
            "use the forwardingTo or sanitiseForwardingTo identifiers, got %r" % (problems,)
        )

    def test_a_re_added_forwarding_to_member_fails_the_health_check(self):
        """Re-adding only the `forwarding_to` member makes the health check report it.

        One edit on the real source: the member is inserted back into the handler's
        JSON body. On the unchanged base the member is already present, so the edit
        adds a second one; after the fix it is the only one. Either way the check must
        report it, so the control is load-bearing before and after the fix.
        """
        real_source = self._real_routes_source()
        sample = real_source.replace(
            '\\"status\\":\\"ok\\"',
            '\\"status\\":\\"ok\\",\\"forwarding_to\\":${escapeJsonString(forwardingTo)}',
            1,
        )
        assert sample != real_source, "the re-added-member sample must differ from the real source"
        problems = self._health_body_problems(sample)
        assert FORWARDING_MEMBER_MESSAGE in problems, (
            "whisper-server contract: a re-added forwarding_to member must be reported, "
            "got %r" % (problems,)
        )

    def test_a_renamed_health_handler_fails_the_health_check(self):
        """Renaming only the `get("/health")` route makes the check report it missing.

        One edit on the real source: `get("/health")` -> `get("/healthx")`. The pin keys
        on the route declaration's exact line shape -- `^[ \\t]*get("/health")` in the
        COMMENT-SCANNED source with string literals KEPT -- so the handler is found by
        that declaration alone. A renamed or deleted handler is therefore reported
        instead of passing unnoticed, before and after the fix.
        """
        real_source = self._real_routes_source()
        sample = real_source.replace('get("/health")', 'get("/healthx")', 1)
        assert sample != real_source, "the renamed-handler sample must differ from the real source"
        problems = self._health_body_problems(sample)
        assert MISSING_HEALTH_HANDLER_MESSAGE in problems, (
            "whisper-server contract: a renamed /health handler must be reported, "
            "got %r" % (problems,)
        )

    def test_a_re_added_forwarding_to_identifier_fails_the_source_check(self):
        """Re-adding only a `forwardingTo` identifier to the routes source fails the check.

        One edit on the real source: a `forwardingTo: String = ""` parameter is
        inserted next to the `uptime` parameter. On the unchanged base the identifier
        is already present; after the fix this is the only one. Either way the check
        must report it, naming TranscriptionRoutes.kt.
        """
        sources = self._whisper_main_source_map()
        real_source = sources[ROUTES_SOURCE_REL]
        sample = real_source.replace(
            '    uptime: () -> String = { "0h0m0s" },\n',
            '    uptime: () -> String = { "0h0m0s" },\n'
            '    forwardingTo: String = "",\n',
            1,
        )
        assert sample != real_source, "the re-added-identifier sample must differ from the real source"
        sources[ROUTES_SOURCE_REL] = sample
        problems = self._identifier_problems(sources)
        assert FORWARDING_TO_MESSAGE % "TranscriptionRoutes.kt" in problems, (
            "whisper-server contract: a re-added forwardingTo identifier must be reported, "
            "got %r" % (problems,)
        )

    def test_a_leftover_sanitise_identifier_in_whisper_server_fails_the_check(self):
        """A leftover `sanitiseForwardingTo` in WhisperServer.kt fails the module-wide check.

        One edit on the real WhisperServer.kt text: a `sanitiseForwardingTo` declaration
        is inserted above `formatUptime`. On the unchanged base the identifier is already
        present; after the fix this is the only one. Either way the check must report it,
        naming WhisperServer.kt.
        """
        sources = self._whisper_main_source_map()
        real_source = sources[MAIN_SOURCE_REL]
        sample = real_source.replace(
            "internal fun formatUptime(",
            'private val sanitiseForwardingTo: String = ""\n'
            "internal fun formatUptime(",
            1,
        )
        assert sample != real_source, "the leftover-identifier sample must differ from the real source"
        sources[MAIN_SOURCE_REL] = sample
        problems = self._identifier_problems(sources)
        assert SANITISE_FORWARDING_TO_MESSAGE % "WhisperServer.kt" in problems, (
            "whisper-server contract: a leftover sanitiseForwardingTo identifier must be "
            "reported, got %r" % (problems,)
        )


    def _worker_count_problems(self, source_text):
        """Empty list == main gives the worker the configured worker count (ADR-052).

        Reads the comment-scanned source. main binds `val <cfg> = WhisperConfig.fromEnv(` and
        `val <worker> = QueueWorker(...)`; that call must carry the named argument
        `workers = <cfg>.workers`. Without it the store allows N jobs but one loop runs them.
        """
        problems = []
        code = _scan_kotlin(source_text, keep_strings=False)
        main_decl = re.search(r"(?m)^fun\s+main\s*\(", code)
        if not main_decl:
            return ["main is missing"]
        brace = code.find("{", main_decl.end())
        body = code[brace + 1:_close_of(code, brace)]
        cfg = re.search(r"(?m)^[ \t]*val\s+(\w+)\s*=\s*WhisperConfig\.fromEnv\s*\(", body)
        if not cfg:
            return ["main does not bind `val <config> = WhisperConfig.fromEnv(`"]
        call = re.search(r"(?m)^[ \t]*val\s+\w+\s*=\s*QueueWorker\s*\(", body)
        if not call:
            return ["main does not bind `val <worker> = QueueWorker(`"]
        open_idx = call.end() - 1
        args = _top_level_args(body[open_idx + 1:_close_of(body, open_idx)])
        wanted = "workers=%s.workers" % cfg.group(1)
        if not any(re.sub(r"\s+", "", a) == wanted for a in args):
            problems.append(
                "main's QueueWorker( call must pass `workers = %s.workers` (ADR-052), got %r"
                % (cfg.group(1), [a.strip() for a in args])
            )
        return problems

    def test_the_real_main_passes_the_worker_count(self):
        """Green on the tip: main's QueueWorker gets the configured worker count."""
        problems = self._worker_count_problems(self._real_source())
        assert problems == [], "whisper-server contract: %r" % (problems,)

    def test_a_main_without_the_worker_count_fails_the_check(self):
        """Control: dropping the argument is reported."""
        real_source = self._real_source()
        sample = real_source.replace(", workers = config.workers)", ")", 1)
        assert sample != real_source, "the sample must differ from the real source"
        problems = self._worker_count_problems(sample)
        assert problems and "workers = config.workers" in problems[0], (
            "whisper-server contract: a QueueWorker without the worker count must be reported, "
            "got %r" % (problems,)
        )

    def test_a_main_with_a_fixed_worker_count_fails_the_check(self):
        """Control: a literal count instead of the configured one is reported."""
        real_source = self._real_source()
        sample = real_source.replace("workers = config.workers)", "workers = 1)", 1)
        assert sample != real_source, "the sample must differ from the real source"
        problems = self._worker_count_problems(sample)
        assert problems, "whisper-server contract: a fixed worker count must be reported"


if __name__ == "__main__":
    unittest.main()
