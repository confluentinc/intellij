package io.confluent.intellijplugin.e2e.objects

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.ui.components.common.IdeaFrameUI
import com.intellij.driver.sdk.ui.components.common.ideFrame
import com.intellij.driver.sdk.ui.components.elements.JButtonUiComponent
import com.intellij.driver.sdk.ui.components.elements.JComboBoxUiComponent
import com.intellij.driver.sdk.ui.components.elements.button
import com.intellij.driver.sdk.ui.components.elements.comboBox
import com.intellij.driver.sdk.ui.components.elements.table

/** One row of the Consumer editor's results table; an "Error" key marks the plugin's error rows. */
class ConsumerRow(
    val topic: String,
    val key: String,
    val value: String,
    val partition: String,
    val offset: String,
) {
    override fun toString() = "ConsumerRow(topic=$topic, key=$key, value=$value, partition=$partition, offset=$offset)"
}

/** The Consumer editor the tool window's Consumer action opens. */
class ConsumerEditor(private val driver: Driver) {

    fun topicCombo(): JComboBoxUiComponent = frame { comboBox("//div[@class='ComboBox' and @accessiblename='Topic:']") }

    fun startFrom(option: String) =
        frame { comboBox("//div[@class='ComboBox' and @accessiblename='Start from:']") }.selectItem(option)

    // the button swaps its text while consuming
    fun startButton(): JButtonUiComponent = frame { button(START) }

    fun stopButton(): JButtonUiComponent = frame { button(STOP) }

    /** The results table's rows, as its cell renderers show them. */
    fun rows(): List<ConsumerRow> =
        frame { table("//div[@class='MaterialTable']") }.content().values.map { cells ->
            fun cell(column: Int) = cells[column].orEmpty()
            ConsumerRow(cell(TOPIC), cell(KEY), cell(VALUE), cell(PARTITION), cell(OFFSET))
        }

    private fun <T> frame(block: IdeaFrameUI.() -> T): T = driver.ideFrame().block()

    private companion object {
        const val START = "Start Consuming"
        const val STOP = "Stop Consuming"
        // the consumer's columns: Topic, Timestamp, Key, Value, Partition, Offset
        const val TOPIC = 0
        const val KEY = 2
        const val VALUE = 3
        const val PARTITION = 4
        const val OFFSET = 5
    }
}
