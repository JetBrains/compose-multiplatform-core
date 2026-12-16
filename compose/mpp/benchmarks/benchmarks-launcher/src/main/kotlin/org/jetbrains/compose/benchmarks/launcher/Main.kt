/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.jetbrains.compose.benchmarks.launcher

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.core.terminal
import com.github.ajalt.clikt.output.MordantHelpFormatter
import com.github.ajalt.mordant.terminal.Terminal
import com.github.ajalt.clikt.parameters.options.*
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.double
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.restrictTo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.jetbrains.compose.benchmarks.data.BenchmarkCase
import org.jetbrains.compose.benchmarks.report.generateHtmlReport
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.*
import kotlin.math.round

private val cases = BenchmarkCase.entries.map { it.id }
private val defaultTargets = listOf("jvm", "macos", "js", "wasmJs", "ios")
private val availableTargets = defaultTargets + "wasmD8"
private val modes = listOf("averageFrame", "fps", "realFrames", "startup")
private val json = Json { prettyPrint = true; encodeDefaults = true; explicitNulls = false }

fun main(args: Array<String>) {
    if (args.firstOrNull() == "report") {
        Report().main(args.drop(1).ifEmpty { listOf("--help") })
    } else {
        Launcher(args.toList()).main(browserArguments(args))
    }
}

// Clikt's varargValues stops at punctuation, including '/' in absolute browser paths.
// Feed each browser as an attached option value instead, preserving spaces inside paths.
private fun browserArguments(args: Array<String>): List<String> = buildList {
    var browsers = false
    for (arg in args) {
        when {
            arg == "--browser" -> {
                browsers = true
                add(arg)
            }
            browsers && !arg.startsWith("-") -> {
                if (last() == "--browser") removeAt(lastIndex)
                add("--browser=$arg")
            }
            else -> {
                browsers = arg.startsWith("--browser=")
                add(arg)
            }
        }
    }
}

private class Launcher(private val invocationArguments: List<String>) : CliktCommand(name = "benchmarks-launcher") {
    init {
        context {
            readArgumentFile = null
            // Mordant 3.0.2 can fail when detecting the Windows terminal size through FFM.
            // A reproducer from the repo root:
            // ./run-benchmarks.sh --target=jvm --compose-version=local --benchmarks=TextLayout
            // It crashes with "Cannot cast java.lang.Integer to java.lang.foreign.MemorySegment"
            // instead of "Error: no such option --benchmarks"
            if (isWindows) terminal = Terminal(width = 79, height = 24)
            helpFormatter = {
                MordantHelpFormatter(it, showDefaultValues = true, showRequiredTag = true)
            }
        }
    }

    override fun help(context: Context) = """
        Build and run release benchmarks for each combination of Kotlin version, Compose version,
        and target. Each selected browser runs on every web target; non-web targets ignore browsers.
        Each configuration runs the selected cases and modes with the requested repetitions.
        Results, logs, and an HTML report are saved in a timestamped directory.
        
        > Regenerate reports or compare existing sessions with report; run benchmarks-launcher report --help for details.
        
        Runs on macOS, Linux, and Windows; Apple targets require macOS.
    """.trimIndent()

    override fun helpEpilog(context: Context) = """
        Examples:

        benchmarks-launcher --target jvm --tests LazyGrid TextLayout --modes startup --repeat 3

        benchmarks-launcher --target wasmJs --browser "/Applications/Firefox.app" --tests LazyGrid

        benchmarks-launcher --target jvm --compose-version local --compose-core-path /path/to/core

        Lists accept spaces or commas. Only --target, --tests, and --modes accept all; use it alone.
        wasmD8 must be selected alone, is excluded from all, and supports only averageFrame (default).
        Web targets require --browser. iOS uses the first booted simulator, or boots the first available one.
        Physical iOS devices require explicit --ios-target selection. Missing or ambiguous matches are errors.
        Names require discovery of both simulators and physical iOS devices; use an ID if either discovery fails.
        Compose defaults to local when a core checkout is configured, otherwise to the version catalog.
        Local core sources use their own Kotlin version; --kotlin-version applies to the benchmarks project.
    """.trimIndent()

    // split() resets the value count; use valueSplit to preserve space-separated varargs as well.
    private val targets by option("--target", help = "Targets, space/comma separated, or all; macos and ios require macOS and build for ARM64")
        .choice(availableTargets + "all").varargValues()
        .copy(valueSplit = { it.split(",") }).required()
        .validate {
            require("all" !in it || it == listOf("all")) { "use all alone" }
            val selected = select(it, defaultTargets)
            require("wasmD8" !in selected || selected == listOf("wasmD8")) {
                "wasmD8 must be selected alone (and is not included in all)"
            }
            require(selected.none { it in listOf("ios", "macos") } || isMac) { "Apple targets require macOS" }
            require(selected.none { it in listOf("js", "wasmJs") } || browsers.isNotEmpty()) {
                "web targets require --browser"
            }
        }
    private val composeVersions by option(
        "--compose-version",
        help = "Compose versions or local, space/comma separated"
    ).varargValues().default(emptyList(), defaultForHelp = "local if a core checkout is configured, otherwise version catalog")
    private val kotlinVersions by option(
        "--kotlin-version",
        help = "Published Kotlin and Compose Compiler versions for the benchmarks project, space/comma separated"
    ).varargValues().default(emptyList(), defaultForHelp = "version catalog")
        .validate {
            require(it.flatMap { value -> value.split(",") }.none { value -> value == "local" }) {
                "Kotlin must use published versions"
            }
        }
    private val port by option(help = "Collector TCP port (1-65535); must be free").int().restrictTo(1..65535).default(8090)
    private val tests by option(
        help = "Case names, space/comma separated, or all. Available: ${cases.joinToString()}"
    )
        .choice(cases + "all", metavar = "CASE").varargValues()
        .copy(valueSplit = { it.split(",") })
        .default(listOf("all"), defaultForHelp = "all")
        .check("use all alone") { "all" !in it || it == listOf("all") }
    private val selectedModes by option("--modes", help = "Measurement modes, space/comma separated, or all; startup: startup time, realFrames: on-screen frames, averageFrame/fps: offscreen rendering")
        .choice(modes + "all").varargValues()
        .copy(valueSplit = { it.split(",") })
        .default(emptyList(), defaultForHelp = "averageFrame for wasmD8, all otherwise")
        .check("use all alone") { "all" !in it || it == listOf("all") }
    private val repeat by option(help = "Repetitions of each case/mode").int().restrictTo(min = 1).default(1)
    private val timeout by option(help = "Report timeout in seconds for each test run and environment collection; excludes build time").double()
        .default(300.0)
        .check("must be finite and positive") { it.isFinite() && it > 0 }
    private val outputDir by option(
        "--output-dir",
        help = "Base directory for timestamped results; default: \$OUT_DIR/benchmark-reports, otherwise <project>/out/benchmark-reports",
        metavar = "PATH"
    ).convert { absolutePath(it) }
    private val projectDir by option(
        "--project-dir",
        help = "Standalone benchmarks project directory; default: detected from the working directory or launcher location",
        metavar = "PATH"
    )
        .convert { absolutePath(it) }
    private val corePath by option(
        "--compose-core-path",
        help = "Core checkout for local Compose; default: configured composeCorePath, otherwise ../../.. relative to the benchmarks project",
        metavar = "PATH"
    )
        .convert { absolutePath(it) }
    private val browsers by option("--browser", help = "Browser executables, commands, or macOS .apps; space/comma separated or repeated; required for js/wasmJs, ignored otherwise")
        .multiple()
        .check("browser must not be empty") { values -> values.flatMap { it.split(",") }.none { it.isBlank() } }
    private val webPort by option(
        "--web-port",
        help = "Static HTTP server port for js/wasmJs (0-65535); 0 selects a free port"
    ).int().restrictTo(0..65535).default(0)

    private val iosTarget by option(
        "--ios-target",
        help = "iOS only: simulator UUID, physical iOS device UDID/CoreDevice UUID, or unique name; default: first booted iOS simulator, otherwise boot the first available one",
        metavar = "ID_OR_NAME"
    )
    private val xcodeDevelopmentTeam by option(
        "--apple-development-team",
        help = "Apple development team ID for physical iOS device signing only; default: Xcode project settings",
        metavar = "TEAM_ID"
    )

    override fun run() {
        try {
            val selectedTargets = select(targets, defaultTargets)
            val selectedBrowsers = browsers.flatMap { it.split(",") }.distinct()
            launchSeries(selectedTargets, selectedBrowsers)
        } catch (error: CliktError) {
            throw error
        } catch (error: Exception) {
            echo("Error: ${error.message}", err = true)
            throw ProgramResult(1)
        }
    }

    private fun launchSeries(selectedTargets: List<String>, selectedBrowsers: List<String>) {
        val sessionStarted = System.nanoTime()
        val root = findRoot(projectDir)
        val out = benchmarksOutputDirectory(root)
        val selectedKotlin = selectVersions(kotlinVersions, catalogVersion(root, "kotlin"))
        val catalogCompose = validateVersion(catalogVersion(root, "compose-multiplatform"))
        require(catalogCompose != "local") { "the catalog must contain a published Compose version" }
        val configuredCore = corePath ?: configuredCorePath(root)
        val selectedCompose = selectVersions(composeVersions, if (configuredCore != null) "local" else catalogCompose)
        val selectedTests = select(tests, cases)
        val measurementModes = if (selectedTargets == listOf("wasmD8")) {
            require(selectedModes.isEmpty() || selectedModes.distinct() == listOf("averageFrame")) {
                "wasmD8 supports only --modes averageFrame"
            }
            listOf("averageFrame")
        } else select(selectedModes.ifEmpty { listOf("all") }, modes)
        val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss-SSS").withZone(ZoneOffset.UTC)
            .format(Instant.now())
        val base = outputDir ?: out.resolve("benchmark-reports")
        Files.createDirectories(base)
        val session = Files.createDirectory(base.resolve(stamp))
        val sessionInfo = Session(listOf("benchmarks-launcher") + invocationArguments)
        session.resolve("session.json").writeText(json.encodeToString(sessionInfo) + "\n")
        val summaries = mutableListOf<Summary>()
        val activeProcesses = AtomicReference<Processes?>()
        val shuttingDown = AtomicBoolean()
        val mainThread = Thread.currentThread()
        val hook = Thread({
            shuttingDown.set(true)
            mainThread.interrupt()
            mainThread.join(20_000)
            activeProcesses.get()?.close()
        }, "benchmark-shutdown")
        Runtime.getRuntime().addShutdownHook(hook)
        var interrupted = false
        var reportFailed = false
        val configurations = selectedTargets.flatMap { target ->
            if (target in listOf("js", "wasmJs")) selectedBrowsers.mapIndexed { index, browser ->
                val name = path(browser).name.removeSuffix(".app").replace(Regex("[^A-Za-z0-9._-]"), "_")
                Triple(target, browser, "$target/browser-${index + 1}-$name")
            } else listOf(Triple(target, null, target))
        }
        val total = selectedKotlin.size * selectedCompose.size * configurations.size
        println("Matrix: $total configurations. Results: $session")
        try {
            for (kotlin in selectedKotlin) for (compose in selectedCompose) for ((target, browser, relativeDirectory) in configurations) {
                if (Thread.interrupted() || shuttingDown.get()) throw InterruptedException()
                val local = compose == "local"
                val core = if (local) configuredCore ?: root.resolve("../../..").normalize() else null
                val summary = Summary(
                    target, selectedTests, measurementModes, repeat, timeout,
                    kotlinVersion = kotlin, composeVersion = if (local) catalogCompose else compose,
                    localCompose = local, composeCorePath = core?.toString()
                )
                val directory = session.resolve("kotlin($kotlin)-cmp($compose)-reports/$relativeDirectory")
                Files.createDirectories(directory.parent)
                Files.createDirectory(directory)
                val logs = Files.createDirectory(directory.resolve("logs"))
                val environment = System.getenv().toMutableMap()
                environment["ORG_GRADLE_PROJECT_benchmarkKotlinVersion"] = kotlin
                environment["ORG_GRADLE_PROJECT_benchmarkComposeVersion"] = summary.composeVersion
                // An empty value disables a core checkout configured in gradle.properties.
                environment["ORG_GRADLE_PROJECT_composeCorePath"] = core?.toString().orEmpty()
                val processes = Processes(root, environment, logs.resolve("commands.log"))
                activeProcesses.set(processes)
                summaries.add(summary)
                println("[configuration ${summaries.size}/$total]")
                try {
                    runConfiguration(root, out, directory, logs, summary, processes, shuttingDown, browser)
                } finally {
                    activeProcesses.compareAndSet(processes, null)
                }
                if (summary.error == "interrupted") throw InterruptedException()
            }
        } catch (_: InterruptedException) {
            interrupted = true
        } catch (error: Exception) {
            if (shuttingDown.get()) interrupted = true else throw error
        } finally {
            Thread.interrupted()
            try {
                activeProcesses.getAndSet(null)?.close()
            } finally {
                Thread.interrupted()
                try {
                    sessionInfo.totalTimeSeconds = (System.nanoTime() - sessionStarted) / 1_000_000_000
                    session.resolve("session.json").writeText(json.encodeToString(sessionInfo) + "\n")
                    println("Generating HTML report...")
                    val html = generateHtmlReport(session)
                    println("HTML report: $html")
                } catch (error: Exception) {
                    reportFailed = true
                    System.err.println("Cannot generate HTML report: ${error.message}")
                } finally {
                    runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
                }
            }
        }
        val passed = summaries.count { it.error == null && it.runs.all { run -> run.status == "passed" } }
        println("Finished matrix: $passed passed, ${total - passed} failed ($total total). Results: $session")
        if (!shuttingDown.get()) {
            val code = if (interrupted) 130 else if (passed != total || reportFailed) 1 else 0
            if (code != 0) throw ProgramResult(code)
        }
    }

    private fun runConfiguration(
        root: Path, out: Path, directory: Path, logs: Path, summary: Summary,
        processes: Processes, shuttingDown: AtomicBoolean, browser: String?,
    ) {
        val target = summary.target
        val reports = Files.createDirectory(directory.resolve("reports"))
        println("Versions: Kotlin ${summary.kotlinVersion}, Compose ${summary.composeVersion}${if (summary.localCompose) " (local)" else ""}")
        summary.composeCorePath?.let { println("Core: $it (uses its own Kotlin version)") }
        println("Results: $directory")
        try {
            summary.save(directory)
            if (target == "wasmD8") {
                runD8Configuration(root, directory, logs, reports, summary, processes)
                return
            }
            val selectedIosTarget = if (target == "ios") selectIosTarget(iosTarget, processes) else null
            val targetIosDevice = selectedIosTarget as? IosDevice
            val targetIosSimulator = selectedIosTarget as? IosSimulator
            if (targetIosDevice != null) println("iOS device: ${targetIosDevice.name} (${targetIosDevice.udid})")
            if (targetIosSimulator != null) println("Simulator: ${targetIosSimulator.name} (${targetIosSimulator.id})")
            val collectorUrl = "http://127.0.0.1:$port"
            if (targetIosDevice != null) println("Reports: stdout via devicectl")
            val browserPath = if (target in listOf("js", "wasmJs")) executable(
                requireNotNull(browser),
                processes
            ) else null
            val kind = browserPath?.let { browserKind(it) }
            if (browserPath != null) {
                summary.browser = Browser(kind!!, browserPath.toString())
                println("Browser: $kind ($browserPath)")
                if (kind == "safari") {
                    require(isMac) { "Safari requires macOS" }
                    requireSafariClosed(browserPath, processes)
                }
            }
            summary.launcherEnvironment = collectLauncherEnvironment(
                target, summary.composeCorePath?.let { Path.of(it) }, browserPath, selectedIosTarget, processes
            )
            summary.save(directory)
            if (targetIosDevice == null) ensureFreePort(port)
            build(
                root, out, logs, selectedIosTarget, processes, summary.kotlinVersion,
                summary.composeVersion,
                summary.composeCorePath?.let { Path.of(it) }, target
            )
            val app = artifact(root.resolve("benchmarks-app/build"), out, target, targetIosDevice != null)
            if (targetIosDevice != null) processes.run(
                listOf("xcrun", "devicectl", "device", "install", "app", "--device", targetIosDevice.id, app.toString()),
                logs.resolve("device.log"), timeoutSeconds = 120,
            )
            if (targetIosSimulator != null) {
                if (targetIosSimulator.state != "Booted") processes.run(
                    listOf("xcrun", "simctl", "boot", targetIosSimulator.id),
                    logs.resolve("simulator.log")
                )
                processes.run(
                    listOf("xcrun", "simctl", "bootstatus", targetIosSimulator.id, "-b"),
                    logs.resolve("simulator.log")
                )
                processes.run(
                    listOf("xcrun", "simctl", "install", targetIosSimulator.id, app.toString()),
                    logs.resolve("simulator.log")
                )
            }
            if (targetIosDevice == null) ensureFreePort(port)
            val collectorScript = if (isWindows) "benchmarks-collector.bat" else "benchmarks-collector"
            val collectorCommand = listOf(
                root.resolve("benchmarks-collector/build/install/benchmarks-collector/bin/$collectorScript").toString(),
                port.toString(), reports.toString()
            )
            val collector = if (targetIosDevice == null) {
                processes.start(collectorCommand, logs.resolve("collector.log"))
            } else null
            collector.use {
                collector?.let { waitForCollector(it.process, port) }
                val server = if (browserPath != null) WebServer(
                    app,
                    webPort,
                    logs.resolve("web-server.log")
                ) else null
                server.use {
                    val webApplications = if (browserPath != null) processes.manage(
                        WebApplications { log ->
                            SeleniumSession(browserPath, requireNotNull(kind), processes, log, timeout)
                        }
                    ) else null
                    fun run(parameters: List<String>, log: Path, wait: (() -> Boolean) -> Unit) {
                        if (webApplications != null) {
                            webApplications.run(requireNotNull(server).url, parameters, log, wait)
                        } else {
                            runApplication(processes, target, app, selectedIosTarget, parameters, log) { process ->
                                wait { process.isAlive }
                            }
                        }
                    }
                    val environment = EnvironmentCollection(UUID.randomUUID().toString())
                    summary.environment = environment
                    summary.save(directory)
                    println("Collecting target environment...")
                    try {
                        val started = System.nanoTime()
                        run(
                            listOf("environment", environment.id, if (targetIosDevice != null) "stdout" else "$collectorUrl/environment"),
                            logs.resolve("environment.log"),
                        ) { isAlive ->
                            val report = if (targetIosDevice != null) {
                                waitForStdoutReport(
                                    logs.resolve("environment.log"), reports, environment.id,
                                    started, timeout, isAlive,
                                )
                            } else {
                                waitForEnvironment(reports, environment.id, started, timeout, isAlive, requireNotNull(collector).process)
                            }
                            environment.report = directory.relativize(report).toString()
                            environment.collectedAt = Instant.now().toString()
                        }
                    } catch (error: InterruptedException) {
                        throw error
                    } catch (error: Exception) {
                        environment.error = error.message ?: error.toString()
                        System.err.println("Cannot collect target environment: ${environment.error}")
                    } finally {
                        summary.save(directory)
                    }
                    val total = summary.tests.size * summary.modes.size * repeat
                    for ((name, mode, iteration) in benchmarkRuns(
                        summary.tests, summary.modes, repeat, groupStartup = webApplications != null,
                    )) {
                        if (Thread.interrupted()) throw InterruptedException()
                        check(collector == null || collector.process.isAlive) { "collector exited; see logs/collector.log" }
                        val id = UUID.randomUUID().toString()
                        val log = logs.resolve("$id.log")
                        val result = RunResult(id, name, mode, iteration, log = "logs/$id.log")
                        summary.runs.add(result)
                        summary.save(directory)
                        val started = System.nanoTime()
                        println("[${summary.runs.size}/$total] $name / $mode / $id")
                        try {
                            run(
                                listOf(mode, id, if (targetIosDevice != null) "stdout" else "$collectorUrl/reports", name),
                                log,
                            ) { isAlive ->
                                val report = if (targetIosDevice != null) {
                                    waitForStdoutReport(
                                        log,
                                        reports,
                                        id,
                                        started,
                                        timeout,
                                        isAlive,
                                        name,
                                        mode
                                    )
                                } else {
                                    waitForReport(
                                        reports,
                                        id,
                                        name,
                                        mode,
                                        started,
                                        timeout,
                                        isAlive,
                                        requireNotNull(collector).process
                                    )
                                }
                                result.status = "passed"
                                result.report = directory.relativize(report).toString()
                            }
                        } catch (error: InterruptedException) {
                            result.status = "interrupted"
                            throw error
                        } catch (error: Exception) {
                            result.status = "failed"
                            result.error = error.message ?: error.toString()
                            appendLog(log, "\nLauncher: ${error.stackTraceToString()}\n")
                        } finally {
                            result.elapsedSeconds =
                                round((System.nanoTime() - started) / 1_000_000.0) / 1000
                            summary.save(directory)
                        }
                        println("  ${result.status}: ${result.error ?: result.report.orEmpty()}")
                    }
                }
            }
        } catch (_: InterruptedException) {
            summary.error = "interrupted"
        } catch (error: Exception) {
            summary.error = error.message ?: error.toString()
            System.err.println("Error: ${summary.error}")
        } finally {
            Thread.interrupted() // File writes and cleanup must complete after cancellation.
            try {
                processes.close()
            } finally {
                Thread.interrupted()
                if (shuttingDown.get()) summary.error = "interrupted"
                summary.save(directory)
            }
        }
        println("Finished: ${summary.runs.count { it.status == "passed" }}/${summary.runs.size} passed. Results: $directory")
    }

    private fun runD8Configuration(
        root: Path, directory: Path, logs: Path, reports: Path, summary: Summary, processes: Processes,
    ) {
        summary.launcherEnvironment = collectLauncherEnvironment(
            "wasmD8", summary.composeCorePath?.let { Path.of(it) }, null, null, processes,
        )
        summary.save(directory)
        val wrapper = root.resolve(if (isWindows) "gradlew.bat" else "gradlew")
        val command = listOf(
            wrapper.toString(), "--project-cache-dir", root.resolve(".gradle/launcher").toString(),
            "-PbenchmarkKotlinVersion=${summary.kotlinVersion}",
            "-PbenchmarkComposeVersion=${summary.composeVersion}",
            "-PcomposeCorePath=${summary.composeCorePath.orEmpty()}", "--console=plain",
        )
        processes.run(
            command + listOf(":benchmarks-d8-app:prepareWasmJsD8Runtime", ":benchmarks-d8-app:kotlinWasmD8Setup"),
            logs.resolve("gradle-build.log"),
        )
        val output = root.resolve("benchmarks-d8-app/build/reports/benchmark")
        val total = summary.tests.size * repeat
        for ((name, mode, iteration) in benchmarkRuns(summary.tests, summary.modes, repeat, groupStartup = false)) {
            if (Thread.interrupted()) throw InterruptedException()
            val id = UUID.randomUUID().toString()
            val log = logs.resolve("$id.log")
            val result = RunResult(id, name, mode, iteration, log = "logs/$id.log")
            summary.runs.add(result)
            summary.save(directory)
            val started = System.nanoTime()
            println("[${summary.runs.size}/$total] $name / $mode / $id")
            try {
                Files.deleteIfExists(output.resolve("report.json"))
                Files.deleteIfExists(output.resolve("started"))
                Files.deleteIfExists(output.resolve("d8.log"))
                processes.start(
                    command + listOf(":benchmarks-d8-app:wasmJsD8BenchmarkRun", "-PbenchmarkName=$name"), log,
                ).use { child ->
                    waitForD8Report(output, name, timeout, child.process) { source ->
                        val destination = reports.resolve("$id-averageFrame.json")
                        val document = Json.parseToJsonElement(source.readText()).jsonObject
                        destination.writeText(json.encodeToString(JsonObject(
                            document + ("id" to JsonPrimitive(id)),
                        )) + "\n")
                        result.report = directory.relativize(destination).toString()
                    }
                    result.status = "passed"
                }
            } catch (error: InterruptedException) {
                result.status = "interrupted"
                throw error
            } catch (error: Exception) {
                result.status = "failed"
                result.error = error.message ?: error.toString()
                appendLog(log, "\nLauncher: ${error.stackTraceToString()}\n")
            } finally {
                if (output.resolve("d8.log").exists()) {
                    Files.copy(output.resolve("d8.log"), logs.resolve("$id-d8.log"))
                }
                result.elapsedSeconds = round((System.nanoTime() - started) / 1_000_000.0) / 1000
                summary.save(directory)
            }
            println("  ${result.status}: ${result.error ?: result.report.orEmpty()}")
        }
    }

    private fun build(
        root: Path, out: Path, logs: Path, iosTarget: IosTarget?, processes: Processes,
        kotlinVersion: String, composeVersion: String, core: Path?, target: String,
    ) {
        val appTask = when (target) {
            "jvm" -> "packageReleaseUberJarForCurrentOS"
            "macos" -> "linkReleaseExecutableMacosArm64"
            "js" -> "jsBrowserDistribution"
            "wasmJs" -> "wasmJsBrowserDistribution"
            else -> null
        }
        // A separate project cache avoids locking the outer build when launched through Gradle run.
        val wrapper = root.resolve(if (isWindows) "gradlew.bat" else "gradlew")
        val command = buildList {
            addAll(
                listOf(
                    wrapper.toString(),
                    "--project-cache-dir",
                    root.resolve(".gradle/launcher").toString(), ":benchmarks-collector:installDist"
                )
            )
            addAll(listOfNotNull(appTask?.let { ":benchmarks-app:$it" }))
            addAll(
                listOf(
                    "-PbenchmarkKotlinVersion=$kotlinVersion",
                    "-PbenchmarkComposeVersion=$composeVersion",
                    "-PcomposeCorePath=${core?.toString().orEmpty()}"
                )
            )
            add("--console=plain")
        }
        if (iosTarget !is IosDevice) processes.run(command, logs.resolve("gradle-build.log"))
        if (target == "ios") {
            processes.run(
                listOf(
                    "xcodebuild",
                    "-project",
                    root.resolve("benchmarks-ios-app/BenchmarksIosApp.xcodeproj").toString(),
                    "-scheme",
                    "BenchmarksIosApp",
                    "-configuration",
                    "Release",
                    "-sdk",
                    if (iosTarget is IosDevice) "iphoneos" else "iphonesimulator",
                    "-destination",
                    "id=${(iosTarget as? IosDevice)?.udid ?: requireNotNull(iosTarget).id}",
                    "-derivedDataPath",
                    out.resolve("benchmarks-ios-derived").toString(),
                    "ARCHS=arm64",
                ) + if (iosTarget is IosDevice) {
                    buildList {
                        addAll(listOf("-allowProvisioningUpdates"))
                        addAll(listOfNotNull(this@Launcher.xcodeDevelopmentTeam?.let { "DEVELOPMENT_TEAM=$it" }))
                        add("build")
                    }
                } else listOf("CODE_SIGNING_ALLOWED=NO", "build"), logs.resolve("xcode-build.log")
            )
        }
    }

    private fun artifact(appBuild: Path, out: Path, target: String, physicalDevice: Boolean): Path {
        val app = when (target) {
            "jvm" -> appBuild.resolve("compose/jars").let { directory ->
                if (directory.exists()) directory.listDirectoryEntries("*-release.jar")
                    .maxByOrNull { it.getLastModifiedTime() } else null
            }

            "macos" -> appBuild.resolve("bin/macosArm64/releaseExecutable/benchmarks-app.kexe")
            "js", "wasmJs" -> appBuild.resolve("dist/$target/productionExecutable")
            else -> out.resolve("benchmarks-ios-derived/Build/Products/Release-${if (physicalDevice) "iphoneos" else "iphonesimulator"}/BenchmarksIosApp.app")
        }
        check(app != null && app.exists()) { "release artifact not found after build" }
        return app
    }
}

internal fun benchmarkRuns(
    tests: List<String>, modes: List<String>, repeat: Int, groupStartup: Boolean,
): List<Triple<String, String, Int>> {
    val runs = tests.flatMap { name ->
        modes.flatMap { mode -> (1..repeat).map { iteration -> Triple(name, mode, iteration) } }
    }
    return if (groupStartup) runs.sortedBy { if (it.second == "startup") 1 else 0 } else runs
}

private fun absolutePath(value: String): Path = path(value).toAbsolutePath().normalize()

internal fun benchmarksOutputDirectory(root: Path, outDir: String? = System.getenv("OUT_DIR")): Path {
    val directory = outDir?.let { path(it) } ?: root.resolve("out")
    return (if (directory.isAbsolute) directory else root.resolve(directory)).toAbsolutePath().normalize()
}

internal fun findRoot(explicit: Path?): Path {
    fun valid(candidate: Path) = candidate.resolve("settings.gradle.kts").exists() &&
            candidate.resolve("gradlew").exists() && candidate.resolve("benchmarks-app").isDirectory()
    if (explicit != null) {
        if (!valid(explicit)) throw UsageError("not a benchmarks project: $explicit", paramName = "--project-dir")
        return explicit
    }
    val cwd = absolutePath(".")
    val location = Path.of(Launcher::class.java.protectionDomain.codeSource.location.toURI())
    val candidates = sequenceOf(cwd, cwd.resolve("compose/mpp/benchmarks"), location)
        .flatMap { generateSequence(it) { parent -> parent.parent } }
    return candidates.firstOrNull { valid(it) }
        ?: error("cannot find the benchmarks project; pass --project-dir /path/to/benchmarks")
}

private fun select(values: List<String>, available: List<String>): List<String> {
    return if (values == listOf("all")) available else values.distinct()
}

private fun ensureFreePort(port: Int) {
    ServerSocket().use { socket -> socket.bind(InetSocketAddress("127.0.0.1", port)) }
}

private fun waitForCollector(process: Process, port: Int) {
    val started = System.nanoTime()
    while ((System.nanoTime() - started) / 1e9 < 30) {
        check(process.isAlive) { "collector exited; see logs/collector.log" }
        try {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 200) }
            return
        } catch (_: java.io.IOException) {
            Thread.sleep(100)
        }
    }
    error("collector did not start within 30 seconds; see logs/collector.log")
}

private fun waitForReport(
    reports: Path, id: String, name: String, mode: String, started: Long, timeout: Double,
    applicationIsAlive: () -> Boolean, collector: Process,
): Path {
    fun find(): Path? = reports.listDirectoryEntries("$id-*.json").firstOrNull()?.also {
        val report = Json.parseToJsonElement(it.readText()).jsonObject
        check(report.text("id") == id && report.text("name") == name && report.text("type") == mode) {
            "unexpected report contents: $it"
        }
    }
    while (true) {
        find()?.let { return it }
        check(collector.isAlive) { "collector exited; see logs/collector.log" }
        check((System.nanoTime() - started) / 1e9 < timeout) { "no report before test timeout" }
        if (!applicationIsAlive()) return find() ?: error("application exited without a report")
        Thread.sleep(100)
    }
}

private fun waitForEnvironment(
    reports: Path, id: String, started: Long, timeout: Double, applicationIsAlive: () -> Boolean, collector: Process,
): Path {
    fun find(): Path? = reports.listDirectoryEntries("$id-environment-*.json").firstOrNull()?.also {
        val document = Json.parseToJsonElement(it.readText()).jsonObject
        check(document.text("id") == id && "runtime" in document && "type" !in document) {
            "unexpected environment document: $it"
        }
    }
    while (true) {
        find()?.let { return it }
        check(collector.isAlive) { "collector exited; see logs/collector.log" }
        check((System.nanoTime() - started) / 1e9 < timeout) { "no environment before collection timeout" }
        if (!applicationIsAlive()) return find() ?: error("application exited without environment data")
        Thread.sleep(100)
    }
}

@Serializable
private data class Session(
    val launcherCommand: List<String>,
    var totalTimeSeconds: Long? = null,
)

@Serializable
private data class Summary(
    val target: String,
    val tests: List<String>,
    val modes: List<String>,
    val repeat: Int,
    val timeoutSeconds: Double,
    val kotlinVersion: String,
    val composeVersion: String,
    val localCompose: Boolean,
    val composeCorePath: String? = null,
    val runs: MutableList<RunResult> = mutableListOf(),
    var browser: Browser? = null,
    var launcherEnvironment: LauncherEnvironment? = null,
    var environment: EnvironmentCollection? = null,
    var error: String? = null,
) {
    fun save(directory: Path) =
        directory.resolve("summary.json").writeText(json.encodeToString(this) + "\n")
}

@Serializable
private data class Browser(val kind: String, val executable: String)

@Serializable
private data class RunResult(
    val id: String, val name: String, val type: String, val iteration: Int, val log: String,
    var status: String = "interrupted", var elapsedSeconds: Double = 0.0,
    var report: String? = null, var error: String? = null,
)
