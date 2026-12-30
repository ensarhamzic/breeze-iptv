package io.github.ensarhamzic.breeze.data

import java.text.Normalizer
import java.util.Locale

private const val MAX_WORDS = 6
private val whitespace = Regex("\\s+")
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

/** What a name has to contain to be found with [query], in the form of [searchText]. More words than a few are ignored. */
fun searchWords(query: String): List<String> =
    searchText(query).split(whitespace).filter { it.isNotEmpty() }.take(MAX_WORDS)

/**
 * The parts of [name] that [words] were found in, each word where it is first. They are in order and do not
 * touch each other. A letter is always in there with its accents, however they are written.
 */
fun foundIn(name: String, words: List<String>): List<IntRange> {
    val text = StringBuilder()
    // Where the letter in the name begins that each letter of the text comes from.
    val origins = ArrayList<Int>()
    var i = 0
    while (i < name.length) {
        val letter = String(Character.toChars(name.codePointAt(i)))
        val plain = searchText(letter)
        text.append(plain)
        repeat(plain.length) { origins += i }
        i += letter.length
    }
    val isFound = BooleanArray(name.length)
    for (word in words) {
        val first = text.indexOf(word)
        if (first < 0) continue
        val end = origins.drop(first + word.length).firstOrNull { it > origins[first + word.length - 1] } ?: name.length
        isFound.fill(true, origins[first], end)
    }
    val parts = ArrayList<IntRange>()
    for (at in name.indices) {
        if (!isFound[at]) continue
        val last = parts.lastOrNull()
        if (last?.last == at - 1) parts[parts.lastIndex] = last.first..at else parts += at..at
    }
    return parts
}
