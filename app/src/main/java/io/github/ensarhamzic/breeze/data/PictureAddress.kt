package io.github.ensarhamzic.breeze.data

/**
 * What a list gives as the address of a picture, or null if the picture itself is in there: that is
 * too large to keep for every item.
 */
internal fun pictureAddress(text: String?): String? =
    text?.takeUnless { it.trimStart().startsWith("data:", ignoreCase = true) }
