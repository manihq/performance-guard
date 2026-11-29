package io.github.manihq.performanceguard

/**
 * Measures every call of the annotated function and reports it to Performance Guard.
 *
 * ```
 * @PerformanceGuard
 * suspend fun loadDashboard(): Dashboard { ... }
 * ```
 *
 * Nothing else is needed: the Performance Guard compiler plugin adds the timing code
 * at build time, and only for variants where Performance Guard is enabled. In every
 * other build the annotation has no effect at all.
 *
 * Supported: regular and `suspend` functions with a body, in classes, objects,
 * companion objects, at top level and as extensions. Not supported (compile error):
 * `inline`, `@Composable`, abstract/expect/external, local functions and lambdas.
 *
 * @property name a fixed ID for this function. Leave empty to derive the ID from the
 * declaration (`com.example.Repo#load(kotlin.String)`). Set it when you want the
 * baseline to survive renaming the class or function.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
@MustBeDocumented
public annotation class PerformanceGuard(val name: String = "")
