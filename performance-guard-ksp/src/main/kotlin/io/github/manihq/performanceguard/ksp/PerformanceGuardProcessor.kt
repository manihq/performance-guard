package io.github.manihq.performanceguard.ksp

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.FileLocation
import com.google.devtools.ksp.symbol.FunctionKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSPropertyAccessor
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.Modifier
import io.github.manihq.performanceguard.ids.DeclarationKey
import io.github.manihq.performanceguard.ids.PerformanceIds

class PerformanceGuardProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        PerformanceGuardProcessor(
            codeGenerator = environment.codeGenerator,
            logger = environment.logger,
            module = environment.options[OPTION_MODULE] ?: "unknown",
        )

    companion object {
        const val OPTION_MODULE = "performanceGuard.module"
    }
}

/**
 * Finds `@PerformanceGuard` functions, checks they can be instrumented, and writes one
 * metadata manifest per module: `META-INF/performance-guard/<module>.json`.
 *
 * It never touches function bodies (that is the compiler plugin's job) and generates no
 * code that ships in the app. The manifest lets the Gradle plugin list every guarded
 * function, including ones a test run never called ("not exercised").
 */
class PerformanceGuardProcessor(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger,
    private val module: String,
) : SymbolProcessor {

    private val entries = sortedMapOf<String, ManifestEntry>()
    private val sourceFiles = linkedSetOf<KSFile>()

    override fun process(resolver: Resolver): List<KSAnnotated> {
        resolver.getSymbolsWithAnnotation(ANNOTATION).forEach { symbol ->
            val function = symbol as? KSFunctionDeclaration
            if (function == null) {
                if (symbol !is KSPropertyAccessor) logger.error("@PerformanceGuard can only be used on functions.", symbol)
                return@forEach
            }
            val problem = unsupportedReason(function)
            if (problem != null) {
                logger.error("@PerformanceGuard can't be used on '${function.simpleName.asString()}': $problem.", function)
                return@forEach
            }
            val entry = entryFor(function)
            val existing = entries[entry.id]
            if (existing != null && existing != entry) {
                logger.error("Duplicate Performance Guard ID '${entry.id}' (also used at ${existing.sourceFile}:${existing.line}).", function)
                return@forEach
            }
            entries[entry.id] = entry
            function.containingFile?.let(sourceFiles::add)
        }
        return emptyList()
    }

    override fun finish() {
        if (entries.isEmpty()) return
        // Aggregating: the manifest depends on every file that contributed an entry.
        val dependencies = Dependencies(aggregating = true, *sourceFiles.toTypedArray())
        val fileName = "META-INF/performance-guard/" + module.trim(':').replace(':', '-').ifEmpty { "root" }
        codeGenerator.createNewFileByPath(dependencies, fileName, "json").bufferedWriter().use { writer ->
            writer.write(Manifest.toJson(module, entries.values.toList()))
        }
    }

    private fun unsupportedReason(function: KSFunctionDeclaration): String? = when {
        function.functionKind == FunctionKind.LAMBDA -> "lambdas are not supported"
        function.parentDeclaration is KSFunctionDeclaration -> "local functions are not supported"
        function.simpleName.asString() == "<init>" -> "constructors are not supported"
        function.isAbstract -> "it has no body (abstract, interface or external function)"
        Modifier.INLINE in function.modifiers -> "inline functions are copied into their callers"
        Modifier.EXTERNAL in function.modifiers -> "external functions have no Kotlin body"
        Modifier.EXPECT in function.modifiers -> "expect declarations have no body"
        function.annotations.any { it.shortName.asString() == "Composable" && it.annotationType.resolve().declaration.qualifiedName?.asString() == COMPOSABLE } ->
            "@Composable functions are not supported; use Macrobenchmark or Compose tracing"
        else -> null
    }

    private fun entryFor(function: KSFunctionDeclaration): ManifestEntry {
        val parentClass = function.parentDeclaration as? KSClassDeclaration
        val packageName = function.packageName.asString()
        val key = DeclarationKey(
            owner = parentClass?.qualifiedName?.asString() ?: packageName,
            receiver = function.extensionReceiver?.let { typeName(it.resolve()) },
            name = function.simpleName.asString(),
            parameterTypes = function.parameters.map { parameter ->
                val type = typeName(parameter.type.resolve())
                if (parameter.isVararg) PerformanceIds.varargType(type) else type
            },
        )
        val explicitName = function.annotations
            .firstOrNull { it.shortName.asString() == "PerformanceGuard" }
            ?.arguments?.firstOrNull { it.name?.asString() == "name" }?.value as? String
        val id = PerformanceIds.resolve(explicitName, key)
        return ManifestEntry(
            id = id,
            displayName = PerformanceIds.displayName(id),
            module = module,
            packageName = packageName,
            className = parentClass?.qualifiedName?.asString(),
            functionName = function.simpleName.asString(),
            // File name only (not an absolute path) so the manifest is identical on every machine.
            sourceFile = function.containingFile?.fileName,
            line = (function.location as? FileLocation)?.lineNumber,
            isSuspend = Modifier.SUSPEND in function.modifiers,
        )
    }

    /** Must apply the same normalisation as the compiler plugin (see PerformanceIds). */
    private fun typeName(type: KSType, depth: Int = 0): String {
        if (type.isSuspendFunctionType) return "kotlin.coroutines.SuspendFunction${type.arguments.size - 1}"
        if (type.isFunctionType) return "kotlin.Function${type.arguments.size - 1}"
        return when (val declaration = type.declaration) {
            is KSTypeAlias -> if (depth > 8) "kotlin.Any" else typeName(declaration.type.resolve(), depth + 1)
            is KSTypeParameter -> {
                val bound = declaration.bounds.firstOrNull()
                if (bound == null || depth > 8) "kotlin.Any" else typeName(bound.resolve(), depth + 1)
            }
            else -> declaration.qualifiedName?.asString() ?: declaration.simpleName.asString()
        }
    }

    companion object {
        const val ANNOTATION = "io.github.manihq.performanceguard.PerformanceGuard"
        private const val COMPOSABLE = "androidx.compose.runtime.Composable"
    }
}
