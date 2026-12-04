/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.accessibility

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.findNodeWithTag
import androidx.compose.ui.test.isVisibleInContainer
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.uikit.utils.CMPAccessibilityElement
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.Foundation.NSNotFound
import platform.Foundation.NSRange
import platform.UIKit.UIAccessibilityContainerTypeDataTable
import platform.UIKit.UIAccessibilityContainerTypeSemanticGroup
import platform.objc.objc_getProtocol

class AccessibilityCollectionInfoTest {
    @Test
    fun testCollectionMapsToDataTable() = runUIKitInstrumentedTest {
        setContent {
            Column {
                Collection(CollectionInfo(rowCount = 2, columnCount = 2), rows = 2, columns = 2)
                Text("Other", modifier = Modifier.testTag("Other"))
            }
        }

        val collection = element("Collection")
        val cell = element(cellTag(row = 1, column = 0))
        val other = element("Other")

        assertTrue(collection.isDataTable)
        assertFalse(collection.isDataTableCell)
        assertTrue(cell.isDataTableCell)
        assertFalse(cell.isDataTable)
        assertFalse(other.isDataTable)
        assertFalse(other.isDataTableCell)

        assertEquals(2uL, collection.accessibilityRowCount())
        assertEquals(2uL, collection.accessibilityColumnCount())
        cell.accessibilityRowRange().assertEquals(location = 1, length = 1)
        cell.accessibilityColumnRange().assertEquals(location = 0, length = 1)
        assertEquals(cellTag(row = 1, column = 0), collection.cellIdentifier(row = 1, column = 0))
    }

    @Test
    fun testCollectionContainerTypeIsDataTable() = runUIKitInstrumentedTest {
        setContent {
            Collection(CollectionInfo(rowCount = 2, columnCount = 2), rows = 2, columns = 2)
        }

        assertEquals(UIAccessibilityContainerTypeDataTable, findNodeWithTag("Collection").containerType)
    }

    @Test
    fun testLazyColumnWithItemInfoMapsToDataTable() = runUIKitInstrumentedTest {
        setContent {
            LazyColumn(
                Modifier.semantics { collectionInfo = CollectionInfo(rowCount = 3, columnCount = 1) }
                    .testTag("Collection")
            ) {
                items(3) { row ->
                    Text(
                        text = "Item $row",
                        modifier = Modifier
                            .semantics { collectionItemInfo = CollectionItemInfo(row, 1, 0, 1) }
                            .testTag(cellTag(row, column = 0))
                    )
                }
            }
        }

        val collection = element("Collection")
        assertTrue(collection.isDataTable)
        assertEquals(3uL, collection.accessibilityRowCount())
        element(cellTag(row = 1, column = 0)).accessibilityRowRange()
            .assertEquals(location = 1, length = 1)
        assertEquals(cellTag(row = 1, column = 0), collection.cellIdentifier(row = 1, column = 0))
    }

    @Test
    fun testLazyColumnWithoutItemInfoIsNotDataTable() = runUIKitInstrumentedTest {
        setContent {
            // Lazy layouts apply CollectionInfo to their semantics automatically.
            LazyColumn(Modifier.testTag("Collection")) {
                items(3) { row -> Text("Item $row") }
            }
        }

        val collectionNode = findNodeWithTag("Collection")
        assertEquals(UIAccessibilityContainerTypeSemanticGroup, collectionNode.containerType)
        assertFalse((collectionNode.element as CMPAccessibilityElement).isDataTable)
    }

    @Test
    fun testSingleColumnCollectionHidesColumnPosition() = runUIKitInstrumentedTest {
        setContent {
            Collection(CollectionInfo(rowCount = 3, columnCount = 1), rows = 3, columns = 1)
        }

        val cell = element(cellTag(row = 2, column = 0))
        assertEquals(1uL, element("Collection").accessibilityColumnCount())
        cell.accessibilityRowRange().assertEquals(location = 2, length = 1)
        cell.accessibilityColumnRange().assertEqualsNotFound()
    }

    @Test
    fun testSingleRowCollectionHidesRowPosition() = runUIKitInstrumentedTest {
        setContent {
            Collection(CollectionInfo(rowCount = 1, columnCount = 3), rows = 1, columns = 3)
        }

        val cell = element(cellTag(row = 0, column = 2))
        assertEquals(1uL, element("Collection").accessibilityRowCount())
        cell.accessibilityRowRange().assertEqualsNotFound()
        cell.accessibilityColumnRange().assertEquals(location = 2, length = 1)
    }

    @Test
    fun testUnknownCollectionSizeIsReportedAsZero() = runUIKitInstrumentedTest {
        setContent {
            // A negative count means an unknown size (e.g. lazy grids).
            Collection(CollectionInfo(rowCount = -1, columnCount = 1), rows = 2, columns = 1)
        }

        assertEquals(0uL, element("Collection").accessibilityRowCount())
    }

    @Test
    fun testBeyondBoundsItemsAreResolvable() = runUIKitInstrumentedTest {
        val rowCount = 40
        setContent {
            Column(
                modifier = Modifier
                    .semantics { collectionInfo = CollectionInfo(rowCount, 1) }
                    .verticalScroll(rememberScrollState())
                    .testTag("Collection")
            ) {
                repeat(rowCount) { row ->
                    Row(
                        modifier = Modifier
                            .semantics(mergeDescendants = true) {
                                collectionItemInfo = CollectionItemInfo(row, 1, 0, 1)
                            }
                            .testTag(cellTag(row, column = 0))
                            .padding(16.dp)
                    ) {
                        Text("Item $row")
                        Text("Content $row")
                    }
                }
            }
        }

        // The item scrolled out of the viewport can still be focused by iOS accessibility, so
        // the container must resolve its position.
        val lastRow = rowCount - 1
        val rowNode = findNodeWithTag(cellTag(lastRow, column = 0))
        assertFalse(rowNode.isVisibleInContainer)
        (rowNode.element as CMPAccessibilityElement).accessibilityRowRange()
            .assertEquals(location = lastRow, length = 1)
        assertEquals(
            cellTag(lastRow, column = 0),
            element("Collection").cellIdentifier(row = lastRow, column = 0)
        )
    }
}

/**
 * A static collection of [rows] x [columns] text cells, tagged with [cellTag], under the
 * "Collection" container carrying [info].
 */
@Composable
private fun Collection(info: CollectionInfo, rows: Int, columns: Int) {
    Column(Modifier.semantics { collectionInfo = info }.testTag("Collection")) {
        repeat(rows) { row ->
            Row {
                repeat(columns) { column ->
                    Text(
                        text = "Cell $row $column",
                        modifier = Modifier
                            .padding(8.dp)
                            .semantics { collectionItemInfo = CollectionItemInfo(row, 1, column, 1) }
                            .testTag(cellTag(row, column))
                    )
                }
            }
        }
    }
}

private fun cellTag(row: Int, column: Int) = "Cell $row $column"

private fun UIKitInstrumentedTest.element(tag: String) =
    findNodeWithTag(tag).element as CMPAccessibilityElement

private val dataTableProtocol = objc_getProtocol("UIAccessibilityContainerDataTable")
private val dataTableCellProtocol = objc_getProtocol("UIAccessibilityContainerDataTableCell")

private val CMPAccessibilityElement.isDataTable get() = conformsToProtocol(dataTableProtocol)
private val CMPAccessibilityElement.isDataTableCell get() = conformsToProtocol(dataTableCellProtocol)

private fun CMPAccessibilityElement.cellIdentifier(row: Int, column: Int): String? =
    (accessibilityDataTableCellElementForRow(row.toULong(), column.toULong())
        as? CMPAccessibilityElement)?.accessibilityIdentifier()

@OptIn(ExperimentalForeignApi::class)
private fun CValue<NSRange>.assertEquals(location: Int, length: Int) = useContents {
    assertEquals(location.toULong(), this.location, "Unexpected range location")
    assertEquals(length.toULong(), this.length, "Unexpected range length")
}

@OptIn(ExperimentalForeignApi::class)
private fun CValue<NSRange>.assertEqualsNotFound() = useContents {
    assertEquals(NSNotFound.toULong(), location, "Unexpected range location")
    assertEquals(0uL, length, "Unexpected range length")
}
