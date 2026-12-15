package io.confluent.intellijplugin.util.csv

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

class KafkaCsvUtilsTest {

    @Nested
    inner class ReadCsv {
        @TempDir
        lateinit var dir: Path

        private fun read(text: String): CsvTable =
            KafkaCsvUtils.readCsv(dir.resolve("input.csv").apply { writeText(text) }.toString())

        @Test
        fun `should keep every record of a headerless two-column file`() {
            val csv = read("k0,v0\nk1,v1\n")
            assertEquals(listOf("k0", "k1"), (0..1).map { KafkaCsvUtils.getKey(csv, it) })
            assertEquals(listOf("v0", "v1"), (0..1).map { KafkaCsvUtils.getValue(csv, it) })
        }

        @Test
        fun `should accept a headerless single-record file`() {
            val csv = read("only-value\n")
            assertEquals("", KafkaCsvUtils.getKey(csv, 0))
            assertEquals("only-value", KafkaCsvUtils.getValue(csv, 0))
        }

        @Test
        fun `should treat a first row naming key or value as the header`() {
            val csv = read("other,value,key\nx,v0,k0\n")
            assertEquals(1, csv.rows.size)
            assertEquals("k0", KafkaCsvUtils.getKey(csv, 0))
            assertEquals("v0", KafkaCsvUtils.getValue(csv, 0))
            assertEquals("v", KafkaCsvUtils.getValue(read("value\nv\n"), 0))
        }
    }

    @Nested
    inner class Parse {
        @Test
        fun `should handle quotes, escaped quotes, embedded separators and newlines`() {
            val csv = "key,value\r\n\"a,b\",\"say \"\"hi\"\"\"\nk2,\"line1\nline2\"\n"
            assertEquals(
                listOf(listOf("key", "value"), listOf("a,b", "say \"hi\""), listOf("k2", "line1\nline2")),
                KafkaCsvUtils.parse(csv)
            )
        }

        @Test
        fun `should skip blank lines and keep empty cells`() {
            assertEquals(listOf(listOf("key", "value"), listOf("", "v")), KafkaCsvUtils.parse("key,value\n\n,v\n\n"))
        }

        @Test
        fun `should detect semicolon and tab delimiters from the header`() {
            assertEquals(listOf(listOf("key", "value"), listOf("k", "a,b")), KafkaCsvUtils.parse("key;value\nk;a,b"))
            assertEquals(listOf(listOf("key", "value"), listOf("k", "v")), KafkaCsvUtils.parse("key\tvalue\nk\tv"))
        }

        @Test
        fun `should ignore separators inside quoted headers and leading blank lines when detecting the delimiter`() {
            assertEquals(listOf(listOf("source;id;part", "value"), listOf("k", "v")), KafkaCsvUtils.parse("\"source;id;part\",value\nk,v\n"))
            assertEquals(listOf(listOf("key", "value"), listOf("k", "v")), KafkaCsvUtils.parse("\n\nkey;value\nk;v"))
        }

        @Test
        fun `should keep a quoted empty record`() {
            assertEquals(listOf(listOf("value"), listOf(""), listOf("x")), KafkaCsvUtils.parse("value\n\"\"\nx\n"))
        }

        @Test
        fun `should keep cells as raw strings`() {
            assertEquals(listOf(listOf("value"), listOf("007")), KafkaCsvUtils.parse("value\n007"))
        }
    }

    @Nested
    inner class KeyAndValue {
        private val named = CsvTable(listOf("value", "other", "key"), listOf(listOf("v0", "x", "k0"), listOf("v1", "y", "k1")))

        @Test
        fun `should pick key and value columns by name and wrap the row index`() {
            assertEquals("k1", KafkaCsvUtils.getKey(named, 3))
            assertEquals("v0", KafkaCsvUtils.getValue(named, 2))
        }

        @Test
        fun `should fall back to column position for unnamed two- and one-column files`() {
            val two = CsvTable(listOf("a", "b"), listOf(listOf("k", "v")))
            val one = CsvTable(listOf("a"), listOf(listOf("v")))
            assertEquals("k", KafkaCsvUtils.getKey(two, 0))
            assertEquals("v", KafkaCsvUtils.getValue(two, 0))
            assertEquals("", KafkaCsvUtils.getKey(one, 0))
            assertEquals("v", KafkaCsvUtils.getValue(one, 0))
        }

        @Test
        fun `should reject a table with no data rows`() {
            assertThrows<IllegalArgumentException> { CsvTable(listOf("key", "value"), emptyList()) }
        }

        @Test
        fun `should resolve key and value columns once from the header`() {
            assertEquals(2 to 0, named.keyColumn to named.valueColumn)
            val keyOnly = CsvTable(listOf("other", "key", "x"), listOf(listOf("a", "b", "c")))
            assertEquals(1 to -1, keyOnly.keyColumn to keyOnly.valueColumn)
            val two = CsvTable(listOf("", ""), listOf(listOf("k", "v")))
            assertEquals(0 to 1, two.keyColumn to two.valueColumn)
            val one = CsvTable(listOf(""), listOf(listOf("v")))
            assertEquals(-1 to 0, one.keyColumn to one.valueColumn)
        }

        @Test
        fun `should return empty for a short row`() {
            assertEquals("", KafkaCsvUtils.getValue(CsvTable(listOf("key", "value"), listOf(listOf("k"))), 0))
        }
    }
}
