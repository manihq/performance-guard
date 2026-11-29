package io.github.manihq.performanceguard.gradle

import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test

internal object RootTasks {
    const val REPORT = "performanceGuardReport"
    const val CHECK = "performanceGuardCheck"
    const val UPDATE_BASELINE = "performanceGuardUpdateBaseline"
    const val PULL = "performanceGuardPullDeviceResults"
    private const val GROUP = "performance guard"

    fun register(root: Project, extension: PerformanceGuardExtension) {
        val outputDir = root.layout.buildDirectory.dir("performance-guard")
        val report = root.tasks.register(REPORT, PerformanceGuardReportTask::class.java) { task ->
            task.group = GROUP
            task.description = "Runs the instrumented tests and merges their results into performance-report.json."
            task.reportFile.set(outputDir.map { it.file("performance-report.json") })
            task.buildId.set(
                root.providers.environmentVariable("GITHUB_SHA")
                    .orElse(root.providers.environmentVariable("GIT_COMMIT"))
                    .orElse("local"),
            )
            // The root project's own results, if it is a Kotlin module too.
            task.rawResults.from(root.layout.buildDirectory.dir(PerformanceGuardPlugin.RAW_DIR))
        }
        root.tasks.register(CHECK, PerformanceGuardCheckTask::class.java) { task ->
            task.group = GROUP
            task.description = "Compares the performance report with the baseline and fails on regressions."
            task.reportFile.set(report.flatMap { it.reportFile })
            task.baselineFile.set(extension.baselineFile)
            task.summaryFile.set(outputDir.map { it.file("performance-check.txt") })
            task.thresholds.set(extension.thresholds)
            task.warnAt.set(extension.warnAt)
            task.minimumSamples.set(extension.minimumSamples)
            task.noiseFloorMillis.set(extension.noiseFloorMillis)
            task.failOnRegression.set(extension.failOnRegression)
        }
        root.tasks.register(UPDATE_BASELINE, PerformanceGuardUpdateBaselineTask::class.java) { task ->
            task.group = GROUP
            task.description = "Writes the current performance report as the new baseline."
            task.reportFile.set(report.flatMap { it.reportFile })
            task.baselineFile.set(extension.baselineFile)
        }
        root.tasks.register(PULL, PerformanceGuardPullTask::class.java) { task ->
            task.group = GROUP
            task.description = "Flushes and downloads results from the app on a connected device (adb)."
            task.adb.set(extension.adbExecutable)
            task.devicePackage.set(extension.devicePackage)
            task.destination.set(root.layout.buildDirectory.dir("${PerformanceGuardPlugin.RAW_DIR}/device"))
        }
    }

    /** Called for every instrumented module: its results and manifests feed the root report. */
    fun contribute(module: Project, variants: Set<String>, android: Boolean) {
        val testTasks = module.tasks.withType(Test::class.java).matching { test ->
            !android || variants.any { test.name.contains(it, ignoreCase = true) }
        }
        module.rootProject.tasks.named(REPORT, PerformanceGuardReportTask::class.java).configure { task ->
            task.dependsOn(testTasks)
            task.rawResults.from(module.layout.buildDirectory.dir(PerformanceGuardPlugin.RAW_DIR))
            task.manifests.from(module.layout.buildDirectory.dir("generated/ksp"))
        }
    }
}
