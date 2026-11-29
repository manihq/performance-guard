package io.github.manihq.performanceguard.compiler

import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrCatch
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.impl.IrCatchImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrConstImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrThrowImpl
import org.jetbrains.kotlin.ir.types.IrType

/**
 * Every IR node constructor whose shape changes between Kotlin versions lives here,
 * so moving to a new Kotlin version means touching one small file (risk R1).
 * Written against Kotlin 2.0.21.
 */
internal object Compat {
    fun throwExpression(startOffset: Int, endOffset: Int, nothingType: IrType, value: IrExpression): IrExpression =
        IrThrowImpl(startOffset, endOffset, nothingType, value)

    fun catchClause(startOffset: Int, endOffset: Int, parameter: IrVariable, result: IrExpression): IrCatch =
        IrCatchImpl(startOffset, endOffset, parameter, result)

    fun doubleConst(startOffset: Int, endOffset: Int, doubleType: IrType, value: Double): IrExpression =
        IrConstImpl.double(startOffset, endOffset, doubleType, value)
}
