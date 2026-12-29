package io.github.ensarhamzic.breeze.data

import java.text.Normalizer
import java.util.Locale

private val combiningMarks = Regex("\\p{Mn}+")

/** A name as search compares it: lower case, without diacritics or decoration. */
fun searchText(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFKD)
        .replace(combiningMarks, "")
        .lowercase(Locale.ROOT)
        // These have no decomposed form.
        .replace('đ', 'd')
        .replace('ł', 'l')
        .replace('ø', 'o')
        // Lowercasing gives sigma a second form at the end of a word.
        .replace('ς', 'σ')
