# Android Performance Guard — Architecture

Status: **approved**, implementation in progress (see the README for what has landed).

Purpose, in one line: *detect function-level performance regressions in CI, using automatic compile-time instrumentation and statistically defensible comparisons against a known-good baseline.* It is not a general observability framework, and it does not replace Macrobenchmark.

---

## 0. Design decisions

These points go beyond the original spec or deviate from it, and each has a reason:

| # | Decision | Spec said | Why |
|---|---|---|---|
| D1 | Aggregate **into fixed-size histograms on the hot path**. The bounded event ring buffer still exists but is **off by default**, used only for raw-sample export. | Bounded event buffer → aggregation | Percentiles can't be averaged across processes, modules or test runs, but histograms merge exactly. Writing straight into a histogram needs no background thread, drops nothing, and its memory use is fixed in advance. The ring buffer (with `DROP_OLDEST`/`DROP_NEWEST`) remains for anyone who needs raw samples. |
| D2 | Add a tiny **`performance-guard-ids`** module | Not listed | KSP and the compiler plugin must produce *byte-identical* IDs from two different code models (KSP symbols vs IR). One shared formatter, plus a test that runs both on the same code, is the only reliable way. |
| D3 | Split runtime into **`runtime`** (pure JVM) and **`runtime-android`** | One runtime module | Lets the same code run in plain JVM unit tests, so CI can measure without an emulator, and keeps `android.os.Trace` and file-location code out of the core. |
| D4 | Optional `@PerformanceGuard(name = "invoice.create")` | Annotation with no parameters | Renaming a class changes its derived ID and breaks baseline continuity. An explicit name survives renames. If absent, the derived ID is used, exactly as in the spec. |
| D5 | **Reject** `inline`, `@Composable`, local functions, lambdas, constructors, accessors, abstract/expect/external functions, with a compile error | "Do not instrument unless explicitly supported" | Each of these either has no body of its own, gets inlined elsewhere, or (Compose) is rewritten by another compiler plugin in ways a `try/finally` can break. A clear error beats silently skipping. |
| D6 | **Cancellation is its own outcome**, separate from failures, and excluded from latency percentiles | success/failure | A cancelled coroutine's duration is partial. Counting it as a failure, or folding it into p95, would make screens that get closed early look like regressions. |

---

## A. Architecture overview

```text
                       COMPILE TIME (per module, per instrumented variant)
 ┌──────────────────────────────────────────────────────────────────────────────┐
 │  Source: @PerformanceGuard fun createInvoice(...)                            │
 │                                                                              │
 │  ┌─────────────┐   validates targets, computes stable IDs                    │
 │  │    KSP      │── writes META-INF/performance-guard/<module>.json ─────┐    │
 │  │  processor  │   (metadata manifest, no runtime code)                 │    │
 │  └─────────────┘                                                        │    │
 │         │ (generated sources/resources join the compilation)            │    │
 │         ▼                                                               │    │
 │  ┌──────────────────────┐   finds the same annotation in IR,            │    │
 │  │ Kotlin compiler      │   computes the same ID (shared ids module),   │    │
 │  │ plugin (IR transform)│   wraps the body: enter → try → exit          │    │
 │  └──────────────────────┘                                               │    │
 │         │ bytecode now calls PerformanceGuardRuntime                    │    │
 └─────────┼───────────────────────────────────────────────────────────────┼────┘
           ▼                         RUN TIME (tests / benchmark / perf build)
 ┌──────────────────────┐   per-call: nanoTime + atomic histogram update  │
 │ Performance Guard     │   flush: hand-written JSON → build dir / device │
 │ Runtime               │──────────────── raw-results-<process>.json ─────┤
 └──────────────────────┘                                                  │
           ┌───────────────────────────────────────────────────────────────┘
           ▼                         BUILD / CI (root project)
 ┌──────────────────────┐   merges manifests + raw results of all modules
 │ Gradle plugin        │   (histograms merge exactly), de-duplicates IDs
 │ (aggregate task)     │──► build/performance-guard/performance-report.json
 └──────────────────────┘
           ▼
 ┌──────────────────────┐   per ID, per metric: delta vs threshold,
 │ Baseline comparison  │   minimum samples, absolute noise floor,
 │ (report module)      │   environment fingerprint check
 └──────────────────────┘
           ▼
 ┌──────────────────────┐   human-readable summary + machine-readable result
 │ performanceGuardCheck│──► exit 0 PASS / WARNING      non-zero FAIL
 │ (Gradle task or CLI) │
 └──────────────────────┘
```

**Who does what (and only that):**

| Component | Responsible for | Explicitly *not* |
|---|---|---|
| KSP | Find annotated declarations, validate them, compute IDs, write the per-module metadata manifest | Touching function bodies; generating runtime code |
| Compiler plugin | IR instrumentation that keeps the original behaviour exactly | Deciding IDs differently from KSP; I/O |
| Runtime | Timing, sampling, aggregation, bounded memory, export | Reports, baselines, statistics beyond histograms |
| Gradle plugin | Wiring (KSP, compiler plugin, runtime, test tasks), collecting artifacts, aggregation, check task | Statistics logic (delegated to `report`) |
| Report | Data model, JSON schema, merge, baseline compare, text output | Anything Android- or Gradle-specific |
| CLI | Thin `main()` over `report` for non-Gradle CI | Logic of its own |

---

## B. Module dependency graph

```text
performance-guard-annotations      (pure Kotlin, no dependencies)
performance-guard-ids              (pure Kotlin, no dependencies)

performance-guard-ksp          ──► ids, KSP API (compileOnly)
performance-guard-compiler     ──► ids, kotlin-compiler-embeddable (compileOnly)

performance-guard-runtime      ──► (nothing: JDK only, no kotlinx, no reflection)
performance-guard-runtime-android ─► runtime, Android SDK (compileOnly), no AndroidX

performance-guard-report       ──► (nothing: hand-written JSON)
performance-guard-cli          ──► report
performance-guard-gradle-plugin ─► report, Kotlin Gradle Plugin API, KSP Gradle plugin,
                                   AGP API (all compileOnly except report)

sample-app/  (separate included build so it consumes the plugin like a real user)
  app ──► feature-invoice, feature-customer, feature-dashboard, core
```

What ends up where:

| Consumer | Gets |
|---|---|
| App/library module (instrumentation **on**) | `annotations` (compile), `runtime` + `runtime-android` (implementation), KSP processor, compiler plugin |
| App/library module (instrumentation **off**) | `annotations` only. No runtime and no bytecode change, so zero overhead. |
| Root project | Gradle plugin in aggregate mode |
| CI | Gradle task, or the CLI jar |

Rule enforced by the build: runtime never depends on `report` (keeps app size and hot-path code minimal). `ids` is only on the KSP and compiler classpaths, never on an app's.

---

## C. Data flow: from annotation to `performance-report.json`

1. **Developer** writes `@PerformanceGuard suspend fun createInvoice(request: InvoiceRequest): Invoice` in module `:feature-invoice`.
2. **Gradle plugin** has already configured the variant as instrumented. It passes KSP the option `performanceGuard.module=:feature-invoice`, adds the compiler plugin with `enabled=true`, and adds the runtime dependencies.
3. **KSP** finds the function, validates it (D5), computes
   `com.company.invoice.InvoiceRepository#createInvoice(com.company.invoice.InvoiceRequest)`
   and writes `META-INF/performance-guard/feature-invoice.json`:
   `{id, displayName, module, packageName, className, functionName, sourceFile, line, suspend}`.
   The output is sorted by ID, so it's byte-for-byte deterministic.
4. **Compiler plugin** visits the same function in IR, computes the same ID through `ids`, and creates one static *site* field per function in that file:
   `pg$site$3 = PerformanceGuardRuntime.site(id, module, flags, samplingRate, bufferCapacity)`.
   It then wraps the body (section D).
5. **Run time.** A test or benchmark exercises the code. Each call samples, times, and folds the duration into the site's histogram. Nothing is written per call.
6. **Flush.** At JVM shutdown (unit tests), periodically, on `TRIM_MEMORY_UI_HIDDEN`, or on an explicit flush broadcast (Android), the runtime writes `raw-results-<process>-<n>.json`: site ID, module, counts, outcomes, histogram buckets, min, max, sum, dropped-event count, and an environment fingerprint.
7. **Collection.** JVM tests write directly to `build/performance-guard/raw/<task>/`. Device runs write to the app's external media directory, and the plugin pulls them with `adb`.
8. **Aggregation.** The root report task reads the manifests and raw results of every participating module, merges histograms per ID, flags the same ID declared in two modules as an error, lists annotated functions that never ran as `notExercised`, and writes `performance-report.json` (schema v1).
9. **Compare.** `performanceGuardCheck` loads the baseline, compares, prints the summary, writes `performance-check.txt`, and fails if needed.

---

## D. Instrumentation strategy (IR)

### D.1 Where the plugin runs

The plugin registers an `IrGenerationExtension` through `CompilerPluginRegistrar` (K2-compatible). It runs **after the frontend and before the JVM lowerings**, crucially **before the coroutine state-machine transformation**. So our wrapper is just ordinary Kotlin IR, and the backend treats it exactly as if the developer had written the `try`/`finally` by hand. That one fact is what makes suspend functions safe (D.4).

### D.2 The transformation (all function kinds)

Every supported function body `B` becomes:

```kotlin
val pgStart: Long = site.enter()      // 0L when disabled or not sampled; else System.nanoTime()
var pgOutcome: Int = OUTCOME_SUCCESS
try {
    B                                  // original body, untouched: every `return` stays as is
} catch (pgError: Throwable) {
    pgOutcome = PerformanceGuardRuntime.classify(pgError)  // CANCELLED for CancellationException, else FAILURE
    throw pgError                      // the same instance, rethrown
} finally {
    site.exit(pgStart, pgOutcome)      // no-op when pgStart == 0L; never throws
}
```

Why this exact shape:

- **Return values.** `B` is not rewritten. A `return expr` inside a `try` evaluates `expr`, runs the `finally`, then returns, which is plain Kotlin/JVM semantics. Return types never pass through our code, so there's no boxing and no type juggling.
- **Multiple / early returns.** Every exit path goes through our `finally`. The JVM backend copies finally blocks per exit; that is the standard mechanism.
- **Exceptions.** Caught as `Throwable`, recorded, and **the same instance** is rethrown. No wrapping, no stack-trace change. A `Nothing`-returning function always ends in the catch path and is recorded as a failure, which is correct.
- **The developer's own try/catch/finally** stays inside `B`, unchanged. Our block is the outermost.
- **Default arguments.** The compiler generates a `f$default` bridge that calls `f`. We instrument only the real function, so each call is measured exactly once.
- **`exit` cannot throw.** The runtime catches everything internally and counts internal errors.

### D.3 Per-function "site"

Each instrumented function gets one static field in its file. It's initialized once with a constant ID. Per call there are **no map lookups, no string building and no allocation**: just `site.enter()` / `site.exit()`.

### D.4 Suspend functions

Because the transformation happens before coroutine lowering:

- **Suspension.** `pgStart` and `pgOutcome` are ordinary locals, spilled into the continuation automatically. `finally` runs only when the function really completes.
- **Resumption on another thread.** No `ThreadLocal` anywhere; `System.nanoTime()` is monotonic across threads.
- **Meaning of the measurement.** Time from call to completion *including time suspended* — what the caller experiences.
- **Cancellation.** A `CancellationException` is rethrown untouched, recorded as `CANCELLED` and excluded from latency percentiles (D6).
- **Known cost.** Wrapping a body in `try`/`finally` disables tail-call optimization for suspend functions whose last action is a suspend call.

### D.5 Disabled mode

The Gradle plugin doesn't register the compiler plugin for non-instrumented variants. The bytecode is identical to a build without Performance Guard; a test verifies this.

### D.6 Tracing (optional)

With tracing enabled, sites call the installed `Tracer`. On Android, normal functions use `Trace.beginSection` / `endSection`, suspend functions use `Trace.beginAsyncSection` on API 29+. Section names are shortened to Trace's 127-character limit (short name + hash).

---

## E. Stable IDs

```text
<owner>#<receiver?><name>(<param types>)

owner       class: fully qualified (com.company.invoice.InvoiceRepository)
            top-level: the package (renaming the file mustn't change the ID)
receiver    extension receiver type followed by '.'
name        source name
params      comma-separated, fully qualified, erased types
```

Normalization: type aliases expanded; nullability removed; type arguments removed; a type parameter becomes its first upper bound; primitive varargs become `kotlin.IntArray` etc.; function types become `kotlin.FunctionN` / `kotlin.coroutines.SuspendFunctionN`; `suspend` and module are not part of the ID; an explicit `name = …` replaces the derived ID entirely.

The ID changes only if the owner's FQN, the function name, the receiver type, or the erased parameter types change. Those appear as `NEW` + `REMOVED`, never FAIL.

---

## F. Runtime and overhead

- **Hot path:** one enabled check, one sampling decision, two `nanoTime` calls, one `AtomicLongArray` increment, `LongAdder`s for counters, CAS loops for min/max. No locks, no reflection, no I/O, no allocation per call.
- **Histogram (log32):** 1 per value below 32 ns, then 32 sub-buckets per power of two, up to ~36 minutes; 1184 buckets (~9.5 KB) per site, allocated on the first sample. Midpoint error ≤ 1.6 %.
- **Sampling:** rates of the form 1/N use a counter; others use `ThreadLocalRandom`. All invocations are still counted.
- **Export:** off the hot path; hand-written JSON; atomic temp-file + rename; every failure is caught and counted.

---

## G. Risks and mitigations

| Risk | Mitigation |
|---|---|
| Kotlin compiler API changes | One supported Kotlin line per release; every version-sensitive IR call in `Compat.kt` |
| IR correctness | Body untouched, one outer try; differential tests with and without the plugin; unsupported declarations rejected |
| Suspend functions | Transform before coroutine lowering; no ThreadLocals; cancellation outcome; dedicated tests |
| KSP / compiler agreement | Shared `ids` module; KSP manifest only adds `notExercised` detection, never affects correctness |
| Getting results off devices | Periodic flush, flush on UI hidden, explicit flush broadcast, `adb pull`; JVM tests avoid devices entirely |
| Noise | Minimum samples, absolute noise floor, environment fingerprint (mismatch is not enforced) |
| Shipping instrumentation | Off by default; variant allow-list; release-like variants refused unless explicitly allowed |
| Compose | Composables rejected; use Macrobenchmark and Compose tracing |

---

## H. Comparison rules

For each ID and each configured percentile:

```text
baseline missing                         → NEW
current missing                          → REMOVED
count < minimumSamples (either side)     → INSUFFICIENT_DATA (never FAIL)
environments differ                      → ENV_MISMATCH (not enforced)
current - baseline <= noiseFloor         → PASS
(current - baseline) / baseline > limit  → FAIL
... > limit * warnAt                     → WARNING
else                                     → PASS
```

Exit codes of the CLI: `0` pass (warnings allowed), `1` regression, `2` usage error, `3` invalid input file.

## I. Macrobenchmark and Baseline Profiles

- **Macrobenchmark** measures app-level behaviour from outside (startup, frames, scrolling). Performance Guard measures function-level latency from inside. Benchmark scenarios are a good way to *exercise* guarded functions in realistic flows.
- **Baseline Profiles** are AOT compilation hints that make code faster. A performance *baseline* is a recorded set of timings that detects when code got slower.
