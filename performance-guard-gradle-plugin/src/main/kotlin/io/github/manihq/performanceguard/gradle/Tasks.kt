package io.github.manihq.performanceguard.gradle

import io.github.manihq.performanceguard.report.Aggregator
import io.github.manihq.performanceguard.report.Baseline
import io.github.manihq.performanceguard.report.CompareConfig
import io.github.manihq.performanceguard.report.Comparator
import io.github.manihq.performanceguard.report.Percentile
import io.github.manihq.performanceguard.report.Report
import io.github.manihq.performanceguard.report.Status
import io.github.manihq.performanceguard.report.TextRenderer
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/** Merges every module's raw results and KSP manifests into `performance-report.json`. */
@DisableCachingByDefault(because = "Merging small JSON files is cheaper than a cache round trip")
abstract class PerformanceGuardReportTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val rawResults: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val manifests: ConfigurableFileCollection

    @get:Input
    abstract val buildId: Property<String>

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun aggregate() {
        val results = Aggregator.jsonFiles(rawResults.files)
        val manifestFiles = Aggregator.jsonFiles(manifests.files)
            .filter { it.invariantSeparatorsPath.contains("/META-INF/performance-guard/") }
        if (results.isEmpty()) {
            throw GradleException(
                "Performance Guard found no results. Run with -PperformanceGuard=true (or set performanceGuard.enabled) " +
                    "and make sure tests call @PerformanceGuard functions.",
            )
        }
        val report = Aggregator.aggregate(manifestFiles, results, buildId.get())
        val file = reportFile.get().asFile
        file.parentFile.mkdirs()
        file.writeText(report.toJson() + "\n")
        logger.lifecycle(TextRenderer.renderReport(report))
        logger.lifecycle("Report: ${file.path}")
    }
}

/** Compares the report with the baseline. Fails the build on regressions. */
@DisableCachingByDefault(because = "A pass/fail verdict should always be computed from the current report")
abstract class PerformanceGuardCheckTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val reportFile: RegularFileProperty

    @get:Internal
    abstract val baselineFile: RegularFileProperty

    @get:Input
    abstract val thresholds: MapProperty<String, Double>

    @get:Input
    abstract val warnAt: Property<Double>

    @get:Input
    abstract val minimumSamples: Property<Int>

    @get:Input
    abstract val noiseFloorMillis: Property<Double>

    @get:Input
    abstract val failOnRegression: Property<Boolean>

    @get:OutputFile
    abstract val summaryFile: RegularFileProperty

    init {
        // The baseline may legitimately not exist yet, so it is checked at execution time.
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun check() {
        val report = Report.read(reportFile.get().asFile)
        val baselineFile = baselineFile.get().asFile
        if (!baselineFile.isFile) {
            val message = "No baseline at ${baselineFile.path}. Run ./gradlew ${RootTasks.UPDATE_BASELINE} " +
                "-PperformanceGuard=true on a known-good build and commit the file."
            summaryFile.get().asFile.writeText(message + "\n")
            logger.warn(message)
            return
        }
        val config = CompareConfig(
            thresholds = thresholds.get().mapKeys { (key, _) ->
                Percentile.values().firstOrNull { it.label.equals(key, ignoreCase = true) }
                    ?: throw GradleException("Unknown percentile '$key' in performanceGuard.thresholds (use p50, p90, p95, p99)")
            },
            warnAt = warnAt.get(),
            minimumSamples = minimumSamples.get().toLong(),
            noiseFloorNanos = (noiseFloorMillis.get() * 1_000_000).toLong(),
        )
        val result = Comparator.compare(report, Baseline.read(baselineFile), config)
        val text = TextRenderer.renderComparison(result)
        summaryFile.get().asFile.apply { parentFile.mkdirs() }.writeText(text)
        if (result.status == Status.FAIL) logger.error(text) else logger.lifecycle(text)
        if (result.status == Status.FAIL && failOnRegression.get()) {
            throw GradleException("Performance Guard found regressions. See ${summaryFile.get().asFile.path}")
        }
    }
}

/** Writes the current report as the new baseline. */
@DisableCachingByDefault(because = "Writes a source file the user commits")
abstract class PerformanceGuardUpdateBaselineTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val reportFile: RegularFileProperty

    @get:OutputFile
    abstract val baselineFile: RegularFileProperty

    @TaskAction
    fun update() {
        val baseline = Baseline.from(Report.read(reportFile.get().asFile))
        baseline.write(baselineFile.get().asFile)
        logger.lifecycle("Performance Guard baseline (${baseline.metrics.size} functions) written to ${baselineFile.get().asFile.path}")
    }
}

/** Asks the app on a device to flush, then pulls its result files with adb. */
@UntrackedTask(because = "Reads from a connected device")
abstract class PerformanceGuardPullTask : DefaultTask() {

    @get:Input
    abstract val adb: Property<String>

    @get:Input
    @get:Optional
    abstract val devicePackage: Property<String>

    @get:OutputDirectory
    abstract val destination: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun pull() {
        val pkg = devicePackage.orNull
            ?: throw GradleException("Set performanceGuard.devicePackage to the application ID of the app under test.")
        val dest = destination.get().asFile.apply { deleteRecursively(); mkdirs() }
        exec.exec { it.commandLine(adb.get(), "shell", "am", "broadcast", "-a", "io.github.manihq.performanceguard.FLUSH", "-p", pkg) }
        Thread.sleep(2_000) // the flush runs on a background thread in the app
        val remote = "/sdcard/Android/media/$pkg/performance-guard/."
        val output = ByteArrayOutputStream()
        exec.exec {
            it.commandLine(adb.get(), "pull", remote, dest.absolutePath)
            it.standardOutput = output
            it.isIgnoreExitValue = true
        }
        val count = dest.walkTopDown().count { it.isFile && it.extension == "json" }
        if (count == 0) throw GradleException("No Performance Guard results found on the device at $remote.\n$output")
        logger.lifecycle("Pulled $count result file(s) into ${dest.path}")
    }
}
