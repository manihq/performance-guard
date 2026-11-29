# Performance Guard

Catch performance regressions in Android and Kotlin code before they ship.

Mark a function with `@PerformanceGuard`. A Kotlin compiler plugin wraps it with a
low-overhead timer, your existing tests exercise it, and the build compares the measured
percentiles against a committed baseline. If `p95` got 30 % slower, CI fails and tells you
which function regressed.

```kotlin
class InvoiceRepository(private val api: InvoiceApi) {
    @PerformanceGuard
    suspend fun loadInvoices(customerId: String): List<Invoice> = api.fetch(customerId)
}
```

```
Performance Guard: FAIL

Status   Function                       Change                     Detail
-------  -----------------------------  -------------------------  --------------------------
PASS     CustomerRepository#search      P95 41.2ms → 42.0ms        within thresholds
FAIL     InvoiceRepository#loadInvoices P95 200.0ms → 260.0ms      P95 +30.0% (limit +15.0%)
```

> **Status: in development.** The annotation, ID scheme, runtime, compiler plugin, KSP
> processor and report/compare engine are written and tested. The Android runtime, CLI and
> Gradle plugin (the piece apps apply) are next, followed by the first release. Usage
> instructions below describe the intended setup and will be finalised with v0.1.0.

## How it works

```
 @PerformanceGuard fun ...
        │
        ├─ KSP processor ──────────► META-INF/performance-guard/<module>.json   (what is guarded)
        │
        └─ Kotlin IR plugin ───────► body wrapped in enter()/exit() calls       (how to measure)
                                              │
                         tests / app run      ▼
                                     runtime: histograms per function
                                              │  flush
                                              ▼
                                     raw-results-*.json  (one per process)
                                              │
                         Gradle plugin        ▼
                                     report: merge every module + process
                                              │
                                              ▼
                                     performance-report.json
                                              │
                                              ▼
                     compare with performance-baseline.json  ──►  PASS / WARNING / FAIL
```

1. **KSP** finds every annotated function, rejects ones that can't be measured (inline,
   abstract, `@Composable`, local) and writes a small manifest per module. The manifest is
   how the report knows about guarded functions your tests never called.
2. **The compiler plugin** rewrites each annotated function's IR to:
   `val start = site.enter(); try { body } catch (t) { record failure; throw t } finally { site.exit(start, outcome) }`.
   It runs before coroutine lowering, so suspend functions are timed from first call to
   final resume, including time spent suspended. Return values, exceptions and
   cancellation behave exactly as before. With the plugin disabled the bytecode is
   byte-for-byte identical to a normal build.
3. **The runtime** keeps a lock-free log-bucketed histogram per function (±1.6 % error, no
   allocation per call), counts failures and cancellations separately, and supports
   sampling. It never throws into your code.
4. **The report** merges histograms from every process and module exactly (percentiles
   can't be averaged, histograms can be added), then computes p50/p90/p95/p99.
5. **The comparison** checks each percentile against the baseline with a relative
   threshold *and* an absolute noise floor, needs a minimum sample count before it will
   fail anything, and refuses to enforce when the environment (device, runtime) differs
   from the baseline's.

See [architecture.md](architecture.md) for the full design, including the ID format,
file schemas and the decisions behind them.

## Modules

| Artifact | What it is |
|---|---|
| `performance-guard-annotations` | `@PerformanceGuard` (binary retention, no runtime cost) |
| `performance-guard-ids` | Stable function IDs shared by KSP and the compiler plugin |
| `performance-guard-runtime` | JVM measurement runtime and raw-results writer |
| `performance-guard-compiler` | Kotlin K2 compiler plugin that instruments functions |
| `performance-guard-ksp` | KSP processor that writes the per-module manifest |
| `performance-guard-report` | Aggregation, baseline and comparison engine |
| `performance-guard-runtime-android` | *(next)* Android runtime: auto-init, tracing, flush |
| `performance-guard-cli` | *(next)* `report` / `compare` / `baseline` commands for CI |
| `performance-guard-gradle-plugin` | *(next)* the plugin apps apply; wires everything up |

## Compatibility

Kotlin 2.0.21 (K2). Compiler plugins are tied to the Kotlin version they were built
against; other versions will get their own releases.

## Not a replacement for

- **Macrobenchmark** measures whole user journeys (startup, scrolling, frame timing) on a
  real device. Performance Guard measures individual functions during tests you already
  run, so it is cheap enough to gate every pull request.
- **Baseline Profiles** make code faster by precompiling hot paths. A Performance Guard
  *baseline* is just a record of how fast your code was, to compare against.

## Building

```bash
./gradlew build
```

## License

MIT
