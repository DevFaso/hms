package com.bitnesttechs.hms.patient.features.billing

import com.bitnesttechs.hms.patient.R

internal val moneyOperators = mapOf(
    "ORANGE_MONEY" to R.string.declaration_orange_money,
    "MOOV_MONEY" to R.string.declaration_moov_money,
    "AUTRE" to R.string.declaration_autre
)

internal fun declarationError(amount: Double?, limit: Double, method: String, operator: String?, reference: String, notes: String): Int? = when {
    amount == null || !amount.isFinite() || amount <= 0 || amount > limit || amount > 9_999_999_999 || amount % 1 != 0.0 -> R.string.declaration_amount
    method == "MOBILE_MONEY" && operator !in moneyOperators -> R.string.declaration_operator_required
    method != "CASH" && reference.isBlank() -> R.string.declaration_reference_required
    reference.length > 120 || notes.length > 1000 -> R.string.declaration_length
    hasCardNumber(reference) || hasCardNumber(notes) -> R.string.declaration_card
    else -> null
}

private val digitRuns = Regex("[0-9]+(?:[ -][0-9]+)*")
private fun hasCardNumber(text: String): Boolean {
    for (run in digitRuns.findAll(text)) {
        val groups = run.value.split(' ', '-')
        for (start in groups.indices) {
            var digits = ""
            for (group in groups.drop(start)) {
                digits += group
                if (digits.length > 19) break
                if (digits.length >= 13 && digits.reversed().mapIndexed { index, digit ->
                    val n = digit.digitToInt() * (if (index % 2 == 1) 2 else 1)
                    if (n > 9) n - 9 else n
                }.sum() % 10 == 0) return true
            }
        }
    }
    return false
}
