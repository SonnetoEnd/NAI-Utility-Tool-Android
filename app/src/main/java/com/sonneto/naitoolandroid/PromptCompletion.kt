package com.sonneto.naitoolandroid

import android.content.res.AssetManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.io.IOException
import java.lang.ref.SoftReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class TagScope { ALL, ARTISTS, SUBJECT }
internal data class Completion(val text: String, val category: Int, val count: Int = 0, val alias: String? = null)
internal data class CompletionToken(val start: Int, val end: Int, val query: String) {
    fun insert(value: TextFieldValue, tag: String): TextFieldValue {
        val suffix = if (end == value.text.length) ", " else ""
        return TextFieldValue(value.text.replaceRange(start, end, tag + suffix),
            TextRange(start + tag.length + suffix.length))
    }
}

private fun String.tokenBoundary(i: Int): Boolean = this[i] in ",，、\r\n{}[]" ||
    (this[i] == ':' && (getOrNull(i - 1) == ':' || getOrNull(i + 1) == ':'))

internal fun completionToken(value: TextFieldValue): CompletionToken? {
    if (!value.selection.collapsed) return null
    val text = value.text
    val cursor = value.selection.start
    var start = cursor
    while (start > 0 && !text.tokenBoundary(start - 1)) start--
    while (start < cursor && text[start].isWhitespace()) start++
    for (prefix in interactionPrefixes) {
        if (text.startsWith(prefix, start)) start += prefix.length
    }
    if (start >= cursor || cursor - start > 512) return null
    val query = text.substring(start, cursor)
    if (query.length >= 4 && query.endsWith("__")) return null
    var end = cursor
    while (end < text.length && !text.tokenBoundary(end) && text[end] != '.') end++
    if (end < text.length) while (end > cursor && text[end - 1].isWhitespace()) end--
    return CompletionToken(start, end, query)
}

internal fun wildcardCandidates(query: String, names: List<String>): List<Completion> {
    val key = query.removePrefix("__").trim().replace('\\', '/')
    return names.asSequence().filter { it.startsWith(key, true) || it.substringAfterLast('/').startsWith(key, true) }
        .take(8).map { Completion("__${it}__", -1) }.toList()
}

// The Release132 CSV contains unique (tag, category) pairs sorted by descending
// count. Its last field is an optional quoted list of comma-separated aliases.
// Retain a single string and offsets, not a second object graph of 140k strings.
internal class TagCatalog(private val csv: String) {
    private class Offsets {
        var data = IntArray(16)
        var size = 0
        fun add(row: Int, word: Int) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = row
            data[size++] = word
        }
    }
    private val buckets = mutableMapOf<Char, Offsets>()

    init {
        var row = 0
        while (row < csv.length) {
            val end = csv.indexOf('\n', row).let { if (it < 0) csv.length else it }
            if (end > row) {
                var col = 0
                var word = row
                while (word < end) {
                    if (col == 0 || col >= 3) {
                        while (word < end && (csv[word] == '"' || csv[word].isWhitespace())) word++
                        if (word < end && csv[word] != ',')
                            buckets.getOrPut(csv[word].lowercaseChar()) { Offsets() }.add(row, word)
                    }
                    while (word < end && csv[word] != ',') word++
                    word++
                    col++
                }
            }
            row = end + 1
        }
    }

    fun search(prefix: String, scope: TagScope): List<Completion> {
        val key = prefix.trim().lowercase().replace(' ', '_')
        if (key.isEmpty() || key.any { it in ",\"\r\n" }) return emptyList()
        val bucket = buckets[key.first()] ?: return emptyList()
        val result = ArrayList<Completion>(15)
        var previous = -1
        for (i in 0 until bucket.size step 2) {
            val row = bucket.data[i]
            val word = bucket.data[i + 1]
            if (row == previous || !csv.regionMatches(word, key, 0, key.length, ignoreCase = true)) continue
            val nameEnd = csv.indexOf(',', row)
            val categoryEnd = csv.indexOf(',', nameEnd + 1)
            val countEnd = csv.indexOf(',', categoryEnd + 1)
            if (nameEnd <= row || categoryEnd <= nameEnd || countEnd <= categoryEnd) continue
            val category = csv.substring(nameEnd + 1, categoryEnd).toIntOrNull() ?: continue
            if (scope == TagScope.ARTISTS && category != 1 || scope == TagScope.SUBJECT && category == 1) continue
            val count = csv.substring(categoryEnd + 1, countEnd).toIntOrNull() ?: continue
            val alias = if (word == row) null else {
                var stop = word
                while (stop < csv.length && csv[stop] !in ",\"\r\n") stop++
                csv.substring(word, stop).replace('_', ' ')
            }
            result.add(Completion(csv.substring(row, nameEnd).replace('_', ' '), category, count, alias))
            previous = row
            if (result.size == 15) break
        }
        return result
    }

    companion object {
        @Volatile private var loaded: SoftReference<TagCatalog>? = null
        @Synchronized private fun load(assets: AssetManager) = loaded?.get() ?:
            assets.open("tagsheet/danbooru.csv").bufferedReader().use { TagCatalog(it.readText()) }
                .also { loaded = SoftReference(it) }

        suspend fun suggest(assets: AssetManager, query: String, scope: TagScope, names: List<String>) =
            withContext(Dispatchers.Default) {
                val wildcards = wildcardCandidates(query, names)
                if (query.startsWith("__")) return@withContext wildcards
                val tags = try {
                    val catalog = loaded?.get() ?: withContext(Dispatchers.IO) { load(assets) }
                    catalog.search(query, scope)
                } catch (_: IOException) { emptyList() }
                wildcards + tags
            }
    }
}
