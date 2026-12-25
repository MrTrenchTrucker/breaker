// Fails the build when a library that ships is not named in NOTICE.
//
// The five programs it acts on:
//     :android:app                     releaseRuntimeClasspath
//     :server:modules:sync-api         runtimeClasspath
//     :server:modules:whisper-server   runtimeClasspath
//     :server:modules:training         runtimeClasspath
//     :server:modules:model-mirror     runtimeClasspath
//
// They are picked by their plugin, not by this list: a project that applies the Android
// application plugin or the `application` plugin is checked, so a sixth program is checked
// too. Its name belongs in this header, so that review sees it.
//
// What ships is read from the resolved classpath, so a library that comes along through
// another one is compared like any other. A library counts as named when a numbered NOTICE
// entry holds its group:artifact and writes the resolved version, in the heading of the
// entry or right after the name. An entry that writes several versions accepts each of them.
//
// Applied once from the root build (subprojects { apply(from = ...) }). That runs BEFORE a
// module's own build script, so the task is registered when the plugin arrives and the
// classpath is looked up only when Gradle asks for its value.

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.TaskAction

// No outputs are declared, so the task runs every time it is asked for and its line is in
// every log.
abstract class CheckShippedLibrariesTask : DefaultTask() {
    @get:Input
    abstract val programPath: Property<String>

    @get:Input
    abstract val resolved: Property<ResolvedComponentResult>

    @get:InputFile
    abstract val notice: RegularFileProperty

    @TaskAction
    fun compare() {
        val program: String = programPath.get()
        val faults = mutableListOf<String>()
        val shipped = sortedMapOf<String, MutableSet<String>>()
        val seen = mutableSetOf<ComponentIdentifier>()
        val waiting = mutableListOf<ResolvedComponentResult>(resolved.get())
        while (waiting.isNotEmpty()) {
            val component: ResolvedComponentResult = waiting.removeAt(waiting.lastIndex)
            val id: ComponentIdentifier = component.id
            if (!seen.add(id)) continue
            // A project of this repository is left out by its kind, and its dependencies are read all the same.
            if (id is ModuleComponentIdentifier) {
                shipped.getOrPut(id.group + ":" + id.module) { mutableSetOf() }.add(id.version)
            } else if (id !is ProjectComponentIdentifier) {
                faults.add("$program ships ${id.displayName}, which is neither a project nor a module, so NOTICE cannot be compared")
            }
            for (dependency in component.dependencies) {
                if (dependency is ResolvedDependencyResult) {
                    waiting.add(dependency.selected)
                } else if (dependency is UnresolvedDependencyResult) {
                    faults.add("$program: ${dependency.attempted.displayName} does not resolve, so the list of what ships is not whole")
                }
            }
        }

        val entries: List<List<String>> = numberedEntries(notice.get().asFile.readText(Charsets.UTF_8))
        val version = "\\d+(?:\\.\\d+)+(?:-\\w+)*"
        val versionAlone = Regex("(?<![\\w.-])$version")
        for ((name, versions) in shipped) {
            // A whole name: "a:b" is not found inside "a:b-jvm" or "x.a:b".
            val whole = Regex("(?<![\\w.:-])" + Regex.escape(name) + "(?![\\w-]|\\.\\w)")
            val naming = entries.filter { entry -> entry.any { whole.containsMatchIn(it) } }
            if (naming.isEmpty()) {
                for (shippedVersion in versions) faults.add("$program ships $name $shippedVersion, NOTICE does not name it")
                continue
            }
            val after = Regex("(?<![\\w.:-])" + Regex.escape(name) + "\\s+($version)")
            val written = mutableSetOf<String>()
            for (entry in naming) {
                versionAlone.findAll(entry.first()).forEach { written.add(it.value) }
                for (line in entry) after.findAll(line).forEach { written.add(it.groupValues[1]) }
            }
            for (shippedVersion in versions) {
                if (shippedVersion !in written) {
                    val says: String = if (written.isEmpty()) "no version" else written.joinToString(", ")
                    faults.add("$program ships $name $shippedVersion, NOTICE names it with $says")
                }
            }
        }

        logger.lifecycle("checkShippedLibraries: compared ${shipped.size} libraries of $program with NOTICE")
        if (shipped.isEmpty()) {
            faults.add("$program: the resolved list holds no library, so nothing is compared")
        }
        if (faults.isNotEmpty()) {
            throw GradleException("NOTICE does not match what $program ships:\n" + faults.joinToString("\n") { "  - $it" })
        }
    }

    // The numbered entries of NOTICE: the numbered line and the indented or blank lines under it.
    private fun numberedEntries(text: String): List<List<String>> {
        val start = Regex("^\\d+\\. ")
        val entries = mutableListOf<MutableList<String>>()
        var current: MutableList<String>? = null
        for (line in text.lines()) {
            if (start.containsMatchIn(line)) {
                val entry = mutableListOf(line)
                entries.add(entry)
                current = entry
            } else if (line.isEmpty() || line.startsWith(" ")) {
                current?.add(line)
            } else {
                current = null
            }
        }
        return entries
    }
}

fun checkOnShipping(classpathName: String, callers: Set<String>) {
    // Both are taken from the project here, so the task holds no reference to it when it runs.
    val program: String = path
    val rootOfClasspath = provider { configurations.getByName(classpathName) }
        .flatMap { it.incoming.resolutionResult.rootComponent }
    val checkShippedLibraries = tasks.register<CheckShippedLibrariesTask>("checkShippedLibraries") {
        group = "verification"
        description = "Fails when a library that ships is not named in NOTICE with its version."
        programPath.set(program)
        resolved.set(rootOfClasspath)
        notice.set(rootProject.layout.projectDirectory.file("NOTICE"))
    }
    tasks.matching { it.name in callers }.configureEach { dependsOn(checkShippedLibraries) }
}

pluginManager.withPlugin("com.android.application") {
    checkOnShipping("releaseRuntimeClasspath", setOf("check", "assembleRelease", "bundleRelease"))
}
pluginManager.withPlugin("application") {
    checkOnShipping("runtimeClasspath", setOf("check"))
}
