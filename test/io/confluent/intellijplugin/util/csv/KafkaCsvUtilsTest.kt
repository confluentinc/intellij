package io.confluent.intellijplugin.util.csv

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class KafkaCsvUtilsTest {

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
        fun `should return empty for a short row`() {
            assertEquals("", KafkaCsvUtils.getValue(CsvTable(listOf("key", "value"), listOf(listOf("k"))), 0))
        }
    }
}
