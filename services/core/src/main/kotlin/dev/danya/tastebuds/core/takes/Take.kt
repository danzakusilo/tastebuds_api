package dev.danya.tastebuds.core.takes

import java.math.BigDecimal
import java.time.LocalDate

/** What someone thinks of one work. Not a data class, because its toString would show the text. */
internal class Take(
    /** 0.5 to 5 stars in half steps. */
    val rating: BigDecimal?,
    val text: String?,
    val spoiler: Boolean,
    val loggedOn: LocalDate?,
) {
    fun isSameAs(other: Take): Boolean =
        compareValues(rating, other.rating) == 0 && text == other.text && spoiler == other.spoiler && loggedOn == other.loggedOn
}
