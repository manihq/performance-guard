package io.github.manihq.performanceguard.compiler

import io.github.manihq.performanceguard.ids.DeclarationKey
import io.github.manihq.performanceguard.ids.PerformanceIds
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.declarations.buildField
import org.jetbrains.kotlin.ir.builders.declarations.buildVariable
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetField
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irSet
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irTry
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrField
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrPackageFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpressionBody
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrTypeParameterSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.defaultType
import org.jetbrains.kotlin.ir.types.isUnit
import org.jetbrains.kotlin.ir.util.fileOrNull
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.ir.util.hasAnnotation
import org.jetbrains.kotlin.ir.visitors.IrElementVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/**
 * Wraps the body of every `@PerformanceGuard` function:
 *
 * ```
 * val start = <site>.enter()
 * var outcome = 0
 * return try { <original body> }
 *        catch (e: Throwable) { outcome = PerformanceGuardRuntime.classify(e); throw e }
 *        finally { <site>.exit(start, outcome) }
 * ```
 *
 * The original body is moved, not rewritten, so its `return`s, types and exceptions behave
 * exactly as before. This runs before the JVM backend lowers suspend functions into state
 * machines, so for `suspend` functions the backend treats our try/finally like hand-written
 * code: locals survive suspension and `finally` runs only on real completion.
 *
 * `<site>` is a static field per function, created once, so a call does no lookups.
 */
class PerformanceGuardIrExtension(
    private val settings: InstrumentationSettings,
    private val messages: MessageCollector,
) : IrGenerationExtension {

    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val targets = mutableListOf<Pair<IrFile, IrSimpleFunction>>()
        moduleFragment.acceptVoid(object : IrElementVisitorVoid {
            override fun visitElement(element: org.jetbrains.kotlin.ir.IrElement) {
                element.acceptChildrenVoid(this)
            }

            override fun visitSimpleFunction(declaration: IrSimpleFunction) {
                if (declaration.hasAnnotation(ANNOTATION)) {
                    val file = declaration.fileOrNull
                    if (file != null && validate(declaration, file)) targets += file to declaration
                }
                declaration.acceptChildrenVoid(this)
            }
        })
        if (targets.isEmpty()) return

        val runtime = RuntimeSymbols.find(pluginContext)
        if (runtime == null) {
            val (file, function) = targets.first()
            error(
                file, function,
                "@PerformanceGuard needs io.github.manihq.performanceguard:performance-guard-runtime on the " +
                    "compile classpath. Apply the Performance Guard Gradle plugin, or add the runtime dependency.",
            )
            return
        }

        val counters = HashMap<IrFile, Int>()
        for ((file, function) in targets) {
            val index = counters.merge(file, 1, Int::plus)!!
            instrument(function, file, index, runtime, pluginContext)
        }
    }

    private fun instrument(
        function: IrSimpleFunction,
        file: IrFile,
        index: Int,
        runtime: RuntimeSymbols,
        context: IrPluginContext,
    ) {
        val id = PerformanceIds.resolve(explicitName(function), declarationKey(function))
        val field = createSiteField(function, file, index, id, runtime, context)

        val builder = DeclarationIrBuilder(context, function.symbol, function.startOffset, function.endOffset)
        val originalStatements: List<IrStatement> = when (val body = function.body) {
            is IrBlockBody -> body.statements.toList()
            is IrExpressionBody -> listOf(builder.irReturn(body.expression))
            else -> return
        }
        val returnType = function.returnType

        function.body = builder.irBlockBody {
            val start = irTemporary(
                irCall(runtime.enter).apply { arguments[0] = irGetField(null, field) },
                nameHint = "pgStart",
            )
            val outcome = irTemporary(irInt(OUTCOME_SUCCESS), nameHint = "pgOutcome", isMutable = true)

            val tryResult = irBlock(resultType = returnType) {
                originalStatements.forEach { +it }
                if (returnType.isUnit()) +irUnit()
            }

            val error = buildVariable(
                parent = function,
                startOffset = startOffset,
                endOffset = endOffset,
                origin = IrDeclarationOrigin.CATCH_PARAMETER,
                name = Name.identifier("pgError"),
                type = context.irBuiltIns.throwableType,
            )
            val catchBody = irBlock(resultType = context.irBuiltIns.nothingType) {
                +irSet(
                    outcome,
                    irCall(runtime.classify).apply {
                        arguments[0] = irGetObject(runtime.runtimeClass)
                        arguments[1] = irGet(error)
                    },
                )
                +Compat.throwExpression(startOffset, endOffset, context.irBuiltIns.nothingType, irGet(error))
            }
            val finallyCall = irCall(runtime.exit).apply {
                arguments[0] = irGetField(null, field)
                arguments[1] = irGet(start)
                arguments[2] = irGet(outcome)
            }

            +irReturn(
                irTry(
                    returnType,
                    tryResult,
                    listOf(Compat.catchClause(startOffset, endOffset, error, catchBody)),
                    finallyCall,
                ),
            )
        }
    }

    /** `private static final Site pg$site$N = PerformanceGuardRuntime.site(...)` in the function's file. */
    private fun createSiteField(
        function: IrSimpleFunction,
        file: IrFile,
        index: Int,
        id: String,
        runtime: RuntimeSymbols,
        context: IrPluginContext,
    ): IrField {
        val field = context.irFactory.buildField {
            name = Name.identifier("pg\$site\$$index")
            type = runtime.siteClass.defaultType
            isStatic = true
            isFinal = true
            visibility = DescriptorVisibilities.PUBLIC
            origin = SITE_FIELD_ORIGIN
            startOffset = function.startOffset
            endOffset = function.endOffset
        }
        field.parent = file

        var flags = 0
        if (function.isSuspend) flags = flags or FLAG_SUSPEND
        if (settings.tracing) flags = flags or FLAG_TRACING
        if (settings.bufferDropOldest) flags = flags or FLAG_BUFFER_DROP_OLDEST

        val builder = DeclarationIrBuilder(context, field.symbol, field.startOffset, field.endOffset)
        field.initializer = context.irFactory.createExpressionBody(
            field.startOffset,
            field.endOffset,
            builder.irCall(runtime.site).apply {
                // Kotlin 2.2 argument list: the dispatch receiver comes first, then the value arguments.
                arguments[0] = builder.irGetObject(runtime.runtimeClass)
                arguments[1] = builder.irString(id)
                arguments[2] = builder.irString(settings.module)
                arguments[3] = builder.irInt(flags)
                arguments[4] = Compat.doubleConst(field.startOffset, field.endOffset, context.irBuiltIns.doubleType, settings.samplingRate)
                arguments[5] = builder.irInt(settings.bufferCapacity)
            },
        )
        file.declarations.add(field)
        return field
    }

    /** Rejects declarations we can't instrument safely, with a compile error that says why. */
    private fun validate(function: IrSimpleFunction, file: IrFile): Boolean {
        val reason = when {
            function.body == null -> "it has no body (abstract, interface or external function)"
            function.isInline -> "inline functions are copied into their callers"
            function.isExternal -> "external functions have no Kotlin body"
            function.isExpect -> "expect declarations have no body"
            function.isFakeOverride -> "it is not declared here"
            function.correspondingPropertySymbol != null -> "property accessors are not supported"
            function.parent is IrFunction -> "local functions are not supported"
            function.hasAnnotation(COMPOSABLE) -> "@Composable functions are not supported; use Macrobenchmark or Compose tracing"
            else -> null
        }
        if (reason != null) {
            error(file, function, "@PerformanceGuard can't be used on '${function.name}': $reason.")
            return false
        }
        return true
    }

    private fun explicitName(function: IrSimpleFunction): String? =
        (function.getAnnotation(ANNOTATION)?.arguments?.getOrNull(0) as? IrConst)?.value as? String

    private fun declarationKey(function: IrSimpleFunction): DeclarationKey {
        val owner = when (val parent = function.parent) {
            is IrClass -> parent.fqNameWhenAvailable?.asString() ?: parent.name.asString()
            is IrPackageFragment -> parent.packageFqName.asString()
            else -> ""
        }
        return DeclarationKey(
            owner = owner,
            receiver = function.parameters.firstOrNull { it.kind == IrParameterKind.ExtensionReceiver }?.let { typeName(it.type) },
            name = function.name.asString(),
            parameterTypes = function.parameters.filter { it.kind == IrParameterKind.Regular }.map(::parameterTypeName),
        )
    }

    private fun parameterTypeName(parameter: IrValueParameter): String = typeName(parameter.type)

    /** Erased, non-null, fully qualified name. Type parameters become their first bound. */
    private fun typeName(type: IrType, depth: Int = 0): String {
        val classifier = (type as? org.jetbrains.kotlin.ir.types.IrSimpleType)?.classifier
        if (classifier is IrTypeParameterSymbol) {
            val bound = classifier.owner.superTypes.firstOrNull()
            return if (bound == null || depth > 8) "kotlin.Any" else typeName(bound, depth + 1)
        }
        return type.classFqName?.asString() ?: "kotlin.Any"
    }

    private fun error(file: IrFile, function: IrSimpleFunction, message: String) {
        messages.report(CompilerMessageSeverity.ERROR, message, location(file, function))
    }

    private fun location(file: IrFile, function: IrSimpleFunction): CompilerMessageSourceLocation? {
        val entry = file.fileEntry
        val line = entry.getLineNumber(function.startOffset) + 1
        val column = entry.getColumnNumber(function.startOffset) + 1
        return CompilerMessageLocation.create(entry.name, line, column, null)
    }

    private class RuntimeSymbols(
        val runtimeClass: IrClassSymbol,
        val siteClass: IrClassSymbol,
        val site: IrSimpleFunctionSymbol,
        val classify: IrSimpleFunctionSymbol,
        val enter: IrSimpleFunctionSymbol,
        val exit: IrSimpleFunctionSymbol,
    ) {
        companion object {
            fun find(context: IrPluginContext): RuntimeSymbols? {
                val runtimeClass = context.referenceClass(RUNTIME_CLASS) ?: return null
                val siteClass = context.referenceClass(SITE_CLASS) ?: return null
                fun function(classId: ClassId, name: String) =
                    context.referenceFunctions(CallableId(classId, Name.identifier(name))).singleOrNull()
                return RuntimeSymbols(
                    runtimeClass = runtimeClass,
                    siteClass = siteClass,
                    site = function(RUNTIME_CLASS, "site") ?: return null,
                    classify = function(RUNTIME_CLASS, "classify") ?: return null,
                    enter = function(SITE_CLASS, "enter") ?: return null,
                    exit = function(SITE_CLASS, "exit") ?: return null,
                )
            }
        }
    }

    companion object {
        val ANNOTATION = FqName("io.github.manihq.performanceguard.PerformanceGuard")
        private val COMPOSABLE = FqName("androidx.compose.runtime.Composable")
        private val RUNTIME_PACKAGE = FqName("io.github.manihq.performanceguard.runtime")
        private val RUNTIME_CLASS = ClassId(RUNTIME_PACKAGE, Name.identifier("PerformanceGuardRuntime"))
        private val SITE_CLASS = ClassId(RUNTIME_PACKAGE, Name.identifier("Site"))

        // Must match io.github.manihq.performanceguard.runtime.Outcome / Site.Flags.
        private const val OUTCOME_SUCCESS = 0
        private const val FLAG_SUSPEND = 1
        private const val FLAG_TRACING = 2
        private const val FLAG_BUFFER_DROP_OLDEST = 4

        private val SITE_FIELD_ORIGIN = IrDeclarationOrigin.GeneratedByPlugin(PerformanceGuardPluginKey)
    }
}

object PerformanceGuardPluginKey : org.jetbrains.kotlin.GeneratedDeclarationKey()
