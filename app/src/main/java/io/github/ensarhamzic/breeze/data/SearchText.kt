package io.github.ensarhamzic.breeze.data

import java.text.Normalizer
import java.util.Locale

private val combiningMarks = Regex("\\p{Mn}+")

/** A name as search compares it: lower case, without diacritics. */
fun searchText(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFD)
        .replace(combiningMarks, "")
        .lowercase(Locale.ROOT)
        // These have no decomposed form.
        .replace('đ', 'd')
        .replace('ł', 'l')
        .replace('ø', 'o')
