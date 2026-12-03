package io.confluent.intellijplugin.util.csv

import io.confluent.intellijplugin.util.KafkaMessagesBundle
import java.io.File

/** A parsed CSV file: the header row plus at least one data row. Cells are kept as raw strings. */
class CsvTable(val columns: List<String>, val rows: List<List<String>>)

object KafkaCsvUtils {
    fun readCsv(path: String): CsvTable {
        val records = parse(File(path).readText())
        if (records.size < 2)
            throw Exception(KafkaMessagesBundle.message("exception.message.csv.is.empty", path))
        return CsvTable(records.first(), records.drop(1))
    }

    fun getKey(csv: CsvTable, index: Int): String = cell(
        csv, index, when {
            "key" in csv.columns -> csv.columns.indexOf("key")
            csv.columns.size == 2 -> 0
            else -> -1
        }
    )

    fun getValue(csv: CsvTable, index: Int): String = cell(
        csv, index, when {
            "value" in csv.columns -> csv.columns.indexOf("value")
            csv.columns.size == 2 -> 1
            csv.columns.size == 1 -> 0
            else -> -1
        }
    )

    private fun cell(csv: CsvTable, index: Int, column: Int): String =
        if (column < 0) "" else csv.rows[index % csv.rows.size].getOrElse(column) { "" }

    /**
     * RFC 4180 parsing (quoted fields, `""` escapes, CRLF/LF, newlines inside quotes); blank lines are skipped.
     * The delimiter is whichever of `,` `;` tab appears most in the first line, defaulting to `,`.
     */
    internal fun parse(text: String): List<List<String>> {
        val firstLine = text.lineSequence().firstOrNull().orEmpty()
        val separator = listOf(',', ';', '\t').maxBy { sep -> firstLine.count { it == sep } }

        val records = mutableListOf<List<String>>()
        var record = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false

        fun endRecord() {
            record += field.toString()
            field.clear()
            if (record != listOf("")) records += record
            record = mutableListOf()
        }

        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { field.append('"'); i++ }
                c == '"' -> quoted = !quoted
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
}
