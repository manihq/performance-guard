package io.github.manihq.performanceguard.ids

/**
 * Everything that identifies a guarded function, already normalised by the caller
 * (KSP or the compiler plugin) using the rules in [PerformanceIds].
 *
 * @property owner fully qualified class name (`com.app.Outer.Inner`), or the package
 *   name for top-level functions. Empty string for the root package.
 * @property receiver fully qualified extension receiver type, or `null`.
 * @property name the function's source name.
 * @property parameterTypes fully qualified, erased parameter types, in order.
 */
public data class DeclarationKey(
    val owner: String,
    val receiver: String?,
    val name: String,
    val parameterTypes: List<String>,
)

/**
 * The single definition of how stable IDs look. Both the KSP processor and the
 * compiler plugin call this, so the two can never disagree about formatting.
 *
 * Normalisation rules the callers apply before building a [DeclarationKey]:
 * - type aliases are expanded;
 * - nullability is dropped (`String?` → `kotlin.String`);
 * - type arguments are dropped (`List<Invoice>` → `kotlin.collections.List`);
 * - a type parameter becomes its first upper bound, or `kotlin.Any`;
 * - a `vararg` of a primitive becomes `kotlin.<Primitive>Array`, any other vararg `kotlin.Array`;
 * - `suspend` and the module are not part of the ID.
 */
public object PerformanceIds {

    /** Version of the ID format, written into manifests and reports. */
    public const val FORMAT_VERSION: Int = 1

    /** `com.app.Repo#load(kotlin.String,kotlin.Int)` or `com.app#kotlin.String.trimAll()` */
    public fun format(key: DeclarationKey): String = buildString {
        append(key.owner)
        append('#')
        if (key.receiver != null) {
            append(key.receiver)
            append('.')
        }
        append(key.name)
        append('(')
        key.parameterTypes.joinTo(this, separator = ",")
        append(')')
    }

    /** The ID to use: an explicit `@PerformanceGuard(name = ...)` wins over the derived one. */
    public fun resolve(explicitName: String?, key: DeclarationKey): String =
        explicitName?.trim()?.takeIf { it.isNotEmpty() } ?: format(key)

    /**
     * Short, readable label for reports: `InvoiceRepository#createInvoice`.
     * Explicit names are shown as they are.
     */
    public fun displayName(id: String): String {
        val hash = id.indexOf('#')
        if (hash < 0) return id
        val owner = id.substring(0, hash).substringAfterLast('.')
        val member = id.substring(hash + 1).substringBefore('(')
        // Extension: "kotlin.String.trimAll" → "String.trimAll"
        val receiverDot = member.lastIndexOf('.')
        val shortMember = if (receiverDot >= 0) {
            member.substring(0, receiverDot).substringAfterLast('.') + member.substring(receiverDot)
        } else {
            member
        }
        return if (owner.isEmpty() || owner.first().isLowerCase()) shortMember else "$owner#$shortMember"
    }

    private val primitiveArrays = mapOf(
        "kotlin.Int" to "kotlin.IntArray",
        "kotlin.Long" to "kotlin.LongArray",
        "kotlin.Short" to "kotlin.ShortArray",
        "kotlin.Byte" to "kotlin.ByteArray",
        "kotlin.Char" to "kotlin.CharArray",
        "kotlin.Float" to "kotlin.FloatArray",
        "kotlin.Double" to "kotlin.DoubleArray",
        "kotlin.Boolean" to "kotlin.BooleanArray",
        "kotlin.UInt" to "kotlin.UIntArray",
        "kotlin.ULong" to "kotlin.ULongArray",
        "kotlin.UShort" to "kotlin.UShortArray",
        "kotlin.UByte" to "kotlin.UByteArray",
    )

    /** Type name of a `vararg` parameter whose element type is [elementType]. */
    public fun varargType(elementType: String): String = primitiveArrays[elementType] ?: "kotlin.Array"
}
