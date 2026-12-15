package io.confluent.intellijplugin.util.csv

import io.confluent.intellijplugin.util.KafkaMessagesBundle
import java.io.File

/**
 * A parsed CSV file with at least one data row. Cells are kept as raw strings.
 * [columns] holds the header names, or blanks (one per column) for a headerless file.
 */
class CsvTable(val columns: List<String>, val rows: List<List<String>>) {
    init {
        require(rows.isNotEmpty()) { "CsvTable needs at least one data row" }
    }

    /** Index of the key column, or -1 if there is none. */
    val keyColumn: Int = columns.indexOf("key").takeIf { it >= 0 } ?: if (columns.size == 2) 0 else -1

    /** Index of the value column, or -1 if there is none. */
    val valueColumn: Int = columns.indexOf("value").takeIf { it >= 0 } ?: when (columns.size) {
        2 -> 1
        1 -> 0
        else -> -1
    }
}

object KafkaCsvUtils {
    /**
     * The first row is a header only if it names a `key` or `value` column: the Load from CSV dialog's
     * other formats (one or two columns) are headerless, and there header names would be ignored anyway.
     */
    fun readCsv(path: String): CsvTable {
        val records = parse(File(path).readText())
        val header = records.firstOrNull()?.takeIf { "key" in it || "value" in it }
        val rows = if (header != null) records.drop(1) else records
        if (rows.isEmpty())
            throw Exception(KafkaMessagesBundle.message("exception.message.csv.is.empty", path))
        return CsvTable(header ?: List(rows.first().size) { "" }, rows)
    }

    fun getKey(csv: CsvTable, index: Int): String = cell(csv, index, csv.keyColumn)

    fun getValue(csv: CsvTable, index: Int): String = cell(csv, index, csv.valueColumn)

    private fun cell(csv: CsvTable, index: Int, column: Int): String =
        if (column < 0) "" else csv.rows[index % csv.rows.size].getOrElse(column) { "" }

    /**
     * RFC 4180 parsing (quoted fields, `""` escapes, CRLF/LF, newlines inside quotes); blank lines are skipped.
     * The delimiter is whichever of `,` `;` tab appears most, unquoted, in the header record, defaulting to `,`.
     */
    internal fun parse(text: String): List<List<String>> {
        val separator = detectSeparator(text)

        val records = mutableListOf<List<String>>()
        var record = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var hadQuote = false // a `""` record is an empty value, not a blank line

        fun endRecord() {
            record += field.toString()
            field.clear()
            if (hadQuote || record != listOf("")) records += record
            record = mutableListOf()
            hadQuote = false
        }

        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { field.append('"'); i++ }
                c == '"' -> { quoted = !quoted; hadQuote = true }
                quoted -> field.append(c)
                c == separator -> { record += field.toString(); field.clear() }
                c == '\r' || c == '\n' -> {
                    if (c == '\r' && text.getOrNull(i + 1) == '\n') i++
                    endRecord()
                }
                else -> field.append(c)
            }
            i++
        }
        endRecord()
        return records
    }

    /** Counts unquoted candidates in the first non-blank record (which may span lines inside quotes). */
    private fun detectSeparator(text: String): Char {
        val counts = linkedMapOf(',' to 0, ';' to 0, '\t' to 0)
        var quoted = false
        var started = false
        for (c in text) {
            when {
                c == '"' -> { quoted = !quoted; started = true }
                quoted -> Unit // separators inside quotes don't count
                c == '\r' || c == '\n' -> if (started) break
                else -> { started = true; counts.computeIfPresent(c) { _, n -> n + 1 } }
            }
        }
        return counts.entries.maxBy { it.value }.key
    }
}
