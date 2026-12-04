package io.confluent.intellijplugin.consumer.search

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import io.confluent.intellijplugin.common.models.KafkaFieldType
import io.confluent.intellijplugin.consumer.editor.KafkaRecord
import io.confluent.intellijplugin.consumer.editor.KafkaRecordsOutput
import io.confluent.intellijplugin.core.table.filters.SearchQueryParser
import io.confluent.intellijplugin.core.table.filters.TableFilterHeader
import io.confluent.intellijplugin.core.table.renderers.DateRenderer
import io.confluent.intellijplugin.registry.KafkaRegistryFormat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import javax.swing.JTable
import javax.swing.SwingUtilities
import javax.swing.table.TableRowSorter

class SearchBarControllerTest {

    @Nested
    inner class SearchKeyMap {

        @Test
        fun `consumer map has offset at index 5`() {
            val map = SearchBarController.searchKeyMap(isProducer = false)
            assertEquals(5, map["offset"])
            assertNull(map["duration"])
        }

        @Test
        fun `producer map has duration at index 5`() {
            val map = SearchBarController.searchKeyMap(isProducer = true)
            assertEquals(5, map["duration"])
            assertNull(map["offset"])
        }

        @Test
        fun `shared columns have same model indices across consumer and producer`() {
            val consumer = SearchBarController.searchKeyMap(isProducer = false)
            val producer = SearchBarController.searchKeyMap(isProducer = true)
            listOf("topic", "timestamp", "key", "value", "partition").forEach { col ->
                assertEquals(consumer[col], producer[col], "mismatch for column '$col'")
            }
        }

        @Test
        fun `all search keys map to expected model indices`() {
            val map = SearchBarController.searchKeyMap(isProducer = false)
            assertEquals(0, map["topic"])
            assertEquals(1, map["timestamp"])
            assertEquals(2, map["key"])
            assertEquals(3, map["value"])
            assertEquals(4, map["partition"])
            assertEquals(5, map["offset"])
        }
    }

    @Nested
    @TestApplication
    inner class FilterBehavior {

        private lateinit var disposable: Disposable
        private lateinit var output: KafkaRecordsOutput
        private lateinit var table: JTable
        private lateinit var filterHeader: TableFilterHeader
        private lateinit var controller: SearchBarController

        @BeforeEach
        fun setUp() {
            SwingUtilities.invokeAndWait {
                disposable = Disposer.newDisposable("SearchBarControllerTest")
                val project: Project = mock()
                // Drive the test through KafkaRecordsOutput's real outputModel so changes to its
                // column layout (count, ordering, classes) break this filter test rather than
                // silently diverging from production behavior.
                output = KafkaRecordsOutput(project, isProducer = false)
                Disposer.register(disposable, output)
                table = JTable(output.outputModel, output.outputModel.columnModel).apply {
                    rowSorter = TableRowSorter(model)
                }
                filterHeader = TableFilterHeader(table).apply { externalFilterMode = true }
                controller = SearchBarController(
                    disposable, table, output.outputModel, filterHeader, isProducer = false, freeTextIndex = output.freeTextIndex,
                )
            }
        }

        @AfterEach
        fun tearDown() {
            SwingUtilities.invokeAndWait { Disposer.dispose(disposable) }
        }

        private fun record(
            topic: String,
            key: String,
            value: String,
            partition: Int,
            offset: Long,
            timestampMs: Long = 0L,
        ): KafkaRecord = KafkaRecord(
            keyType = KafkaFieldType.STRING,
            valueType = KafkaFieldType.STRING,
            error = null,
            key = key,
            value = value,
            topic = topic,
            partition = partition,
            offset = offset,
            duration = -1,
            timestamp = timestampMs,
            keySize = 0,
            valueSize = 0,
            headers = emptyList(),
            keyFormat = KafkaRegistryFormat.UNKNOWN,
            valueFormat = KafkaRegistryFormat.UNKNOWN,
        )

        private fun loadRows(records: List<KafkaRecord>) {
            // replace() is synchronous, so the model reflects these rows by the time it returns.
            SwingUtilities.invokeAndWait { output.replace(records) }
        }

        /** Block until queued EDT events (e.g. the model's flush) have run. */
        private fun drainEdt() = SwingUtilities.invokeAndWait { }

        /** Stream a record through the live append path and wait for the flush. */
        private fun appendAndFlush(record: KafkaRecord) {
            SwingUtilities.invokeAndWait { output.outputModel.addBatch(listOf(record)) }
            // The sorter re-evaluates the inserted row only after the flush runs.
            drainEdt()
        }

        private fun setSearchAndFlush(text: String) {
            SwingUtilities.invokeAndWait { controller.searchField.text = text }
            controller.waitForPendingInTest()
        }

        private fun setEditorAndFlush(modelIndex: Int, text: String) {
            SwingUtilities.invokeAndWait {
                val editor = filterHeader.columnsController!!.first { it?.modelIndex == modelIndex }!!
                editor.text = text
            }
            controller.waitForPendingInTest()
        }

        private fun visibleRowCount(): Int = table.rowSorter.viewRowCount

        @Test
        fun `metacharacters in search bar do not throw`() {
            loadRows(listOf(record("topicA", "k1", "value1", 0, 100L)))
            setSearchAndFlush("{[(+*.?^\$|")
            // No exception from either regex compilation or the sort pass = pass.
        }

        @Test
        fun `free-text search matches within multi-line value`() {
            loadRows(
                listOf(
                    record("topicA", "k1", "value1", 0, 100L),
                    record("topicB", "k2", "{\n  \"nested\": \"value with {braces}\"\n}", 1, 200L),
                    record("topicA", "k3", "plain text", 0, 300L),
                )
            )
            setSearchAndFlush("nested")
            assertEquals(1, visibleRowCount())
        }

        @Test
        fun `blank search clears the row filter`() {
            loadRows(
                listOf(
                    record("topicA", "k1", "value1", 0, 100L),
                    record("topicB", "k2", "value2", 1, 200L),
                    record("topicA", "k3", "value3", 0, 300L),
                )
            )
            setSearchAndFlush("topicA")
            assertEquals(2, visibleRowCount())

            setSearchAndFlush("")
            val sorter = table.rowSorter as TableRowSorter<*>
            assertNull(sorter.rowFilter)
            assertEquals(3, visibleRowCount())
        }

        @Test
        fun `column-qualified search bar text populates column editor`() {
            loadRows(
                listOf(
                    record("topicA", "k1", "value1", 0, 100L),
                    record("topicB", "k2", "value2", 1, 200L),
                    record("topicA", "k3", "value3", 0, 300L),
                )
            )
            setSearchAndFlush("topic:topicA")
            val topicEditor = filterHeader.columnsController!!.first { it?.modelIndex == 0 }!!
            assertEquals("topicA", topicEditor.text)
            assertEquals(2, visibleRowCount())
        }

        @Test
        fun `editing a column editor rebuilds search bar text without looping`() {
            loadRows(
                listOf(
                    record("topicA", "k1", "value1", 0, 100L),
                    record("topicB", "k2", "value2", 1, 200L),
                )
            )
            setEditorAndFlush(modelIndex = 0, text = "topicB")
            // Search bar now mirrors the column editor — proves one pass of sync ran.
            assertEquals("topic:topicB", controller.searchField.text)
            assertEquals(1, visibleRowCount())
            // And after the sync, a second flush finds no pending work — proves no loop.
            controller.waitForPendingInTest()
            assertEquals("topic:topicB", controller.searchField.text)
        }

        @Test
        fun `editing a column value with quotes and spaces replaces its token instead of appending`() {
            loadRows(listOf(record("topicA", "k1", "{\"tempf\": \"60.3\"}", 0, 100L)))
            setEditorAndFlush(modelIndex = 3, text = "\"tempf\":60.3")
            setEditorAndFlush(modelIndex = 3, text = "\"tempf\": \"60.3\"")
            setEditorAndFlush(modelIndex = 3, text = "\"tempf\": \"60.3\"")

            val parsed = SearchQueryParser(SearchBarController.searchKeyMap(false)).parse(controller.searchField.text)
            assertEquals(mapOf(3 to "\"tempf\": \"60.3\""), parsed.columnFilters)
            assertEquals("", parsed.freeText)
            assertEquals(1, visibleRowCount())

            // Global bar -> column direction round-trips the same token back into the editor.
            setSearchAndFlush(controller.searchField.text + " ")
            val valueEditor = filterHeader.columnsController!!.first { it?.modelIndex == 3 }!!
            assertEquals("\"tempf\": \"60.3\"", valueEditor.text)
        }

        @Test
        fun `free-text search matches Date column by its rendered yyyy-MM-dd HH-mm-ss format`() {
            // Reviewers reported that typing "-" or "05" against a Timestamp column dropped all rows
            // because the filter was reading Date.toString() ("Fri May 01 ... 2026") instead of the
            // renderer's format ("2026-05-01 14:23:45"). Load rows whose timestamps span two distinct
            // dates and assert the rendered substring matches.
            val day1 = DateRenderer.df.parse("2026-05-01 12:00:00").time
            val day2 = DateRenderer.df.parse("2026-06-15 09:30:00").time
            loadRows(
                listOf(
                    record("topicA", "k1", "v1", 0, 1L, timestampMs = day1),
                    record("topicB", "k2", "v2", 0, 2L, timestampMs = day1),
                    record("topicC", "k3", "v3", 0, 3L, timestampMs = day2),
                )
            )

            // "-" appears in every rendered date but in no Date.toString() — must match all rows.
            setSearchAndFlush("-")
            assertEquals(3, visibleRowCount())

            // "05" matches only the May rows under the rendered format; under Date.toString()
            // ("Fri May 01") it would match nothing.
            setSearchAndFlush("05")
            assertEquals(2, visibleRowCount())

            // Full ISO-like date prefix matches only its day's rows.
            setSearchAndFlush("2026-06-15")
            assertEquals(1, visibleRowCount())
        }

        @Test
        fun `column-qualified timestamp search matches against rendered date format`() {
            val day1 = DateRenderer.df.parse("2026-05-01 12:00:00").time
            val day2 = DateRenderer.df.parse("2026-06-15 09:30:00").time
            loadRows(
                listOf(
                    record("topicA", "k1", "v1", 0, 1L, timestampMs = day1),
                    record("topicB", "k2", "v2", 0, 2L, timestampMs = day2),
                )
            )

            setSearchAndFlush("timestamp:2026-05")
            assertEquals(1, visibleRowCount())
        }

        @Test
        fun `clearing the search text drops the free-text index and shows all rows`() {
            loadRows(
                listOf(
                    record("topicA", "k1", "value1", 0, 100L),
                    record("topicB", "k2", "plain text", 1, 200L),
                )
            )
            setSearchAndFlush("plain")
            assertEquals(1, visibleRowCount())
            assertNotNull(output.freeTextIndex.bitSet)

            setSearchAndFlush("")

            assertNull(output.freeTextIndex.bitSet, "A blank term must deactivate the index")
            assertEquals(2, visibleRowCount())
        }

        @Test
        fun `free-text filter stays live as a new matching row streams in`() {
            loadRows(
                listOf(
                    record("topicA", "k1", "value1", 0, 100L),
                    record("topicA", "k2", "other", 0, 200L),
                )
            )
            setSearchAndFlush("plain")
            assertEquals(0, visibleRowCount(), "Nothing matches the term yet")

            // The term is unchanged; only a new row arrives.
            appendAndFlush(record("topicB", "k3", "plain text", 1, 300L))

            assertEquals(
                1,
                visibleRowCount(),
                "Newly streamed matching row must appear under the active search without retyping",
            )
        }

        @Test
        fun `free-text does not match across a column boundary`() {
            // Free-text is matched per column, so "oo b" must not span key="foo" and value="bar".
            loadRows(listOf(record("topicA", "foo", "bar", 0, 100L)))
            setSearchAndFlush("oo b")
            assertEquals(0, visibleRowCount(), "Needle spanning two columns must not match")
            setSearchAndFlush("foo")
            assertEquals(1, visibleRowCount(), "Needle within a single column matches")
        }

        @Test
        fun `column filter is ANDed with the free-text BitSet`() {
            loadRows(
                listOf(
                    record("topicA", "k1", "plain text", 0, 100L), // matches both
                    record("topicB", "k2", "plain", 0, 200L), // free-text only
                    record("topicA", "k3", "other", 0, 300L), // column filter only
                )
            )
            setSearchAndFlush("topic:topicA plain")
            assertEquals(1, visibleRowCount(), "Only the row satisfying both filters should remain")
        }

        @Test
        fun `clearing the buffer empties the free-text bits but keeps the term active`() {
            loadRows(listOf(record("topicA", "k1", "plain text", 0, 100L)))
            setSearchAndFlush("plain")
            assertEquals(1, visibleRowCount())

            SwingUtilities.invokeAndWait { output.outputModel.clear() }

            val bits = output.freeTextIndex.bitSet
            assertNotNull(bits, "Term is still active after a buffer clear")
            assertTrue(bits!!.isEmpty, "Stale bits from cleared rows must be dropped")

            appendAndFlush(record("topicB", "k2", "plain again", 1, 200L))
            assertEquals(1, visibleRowCount(), "Rows streamed after a clear still match the active term")
        }

        @Test
        fun `cached BitSet is reused when only column filters change`() {
            loadRows(
                listOf(
                    record("topicA", "k1", "plain text", 0, 100L),
                    record("topicB", "k2", "plain", 0, 200L),
                )
            )
            setSearchAndFlush("plain")
            val firstBits = output.freeTextIndex.bitSet
            assertNotNull(firstBits)

            // Same free-text plus a column filter: the filter reruns but the term is unchanged, so no rescan.
            setSearchAndFlush("topic:topicA plain")
            val secondBits = output.freeTextIndex.bitSet

            assertSame(firstBits, secondBits, "Unchanged term must reuse the live BitSet instance")
            assertEquals(1, visibleRowCount(), "The new column filter must still narrow the rows")
        }

        @Test
        fun `editor listeners are re-attached after columnsController is recreated`() {
            loadRows(listOf(record("staleTopic", "sk", "sv", 0, 0L)))
            // Force columnsController recreation by reloading the rows under a fresh sorter.
            // (The header rebuilds its editors when the sorter changes.)
            SwingUtilities.invokeAndWait {
                table.rowSorter = TableRowSorter(output.outputModel)
            }
            loadRows(listOf(record("freshTopic", "nk", "nv", 9, 900L)))
            // Type into the *new* topic editor — must still push through to the search bar.
            setEditorAndFlush(modelIndex = 0, text = "freshTopic")
            assertEquals("topic:freshTopic", controller.searchField.text)
        }
    }
}
