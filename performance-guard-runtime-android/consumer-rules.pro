# Instrumented code calls these from static initialisers; keep them when R8 runs on a
# Performance Guard build (instrumentation is never meant for release builds).
-keep class io.github.manihq.performanceguard.runtime.PerformanceGuardRuntime { public *; }
-keep class io.github.manihq.performanceguard.runtime.Site { public *; }
