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

@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package androidx.compose.mpp.demo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.Button
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectZero
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSIndexPath
import platform.Foundation.NSMakeRange
import platform.Foundation.NSNotFound
import platform.Foundation.NSRange
import platform.UIKit.NSTextAlignmentCenter
import platform.UIKit.UIAccessibilityContainerDataTableCellProtocol
import platform.UIKit.UIAccessibilityContainerDataTableProtocol
import platform.UIKit.UIAccessibilityContainerTypeDataTable
import platform.UIKit.accessibilityContainerType
import platform.UIKit.UICollectionView
import platform.UIKit.UICollectionViewCell
import platform.UIKit.UICollectionViewDataSourceProtocol
import platform.UIKit.UICollectionViewFlowLayout
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UILabel
import platform.UIKit.UIListContentConfiguration
import platform.UIKit.UITableView
import platform.UIKit.UITableViewCell
import platform.UIKit.UITableViewCellStyle
import platform.UIKit.UITableViewDataSourceProtocol
import platform.UIKit.UITableViewStyle
import platform.UIKit.UIViewAutoresizingFlexibleHeight
import platform.UIKit.UIViewAutoresizingFlexibleWidth
import platform.UIKit.indexPathForItem
import platform.UIKit.indexPathForRow
import platform.UIKit.item
import platform.UIKit.row
import platform.darwin.NSInteger
import platform.darwin.NSUInteger
import platform.darwin.NSObject

/*
 * Side-by-side comparisons of the CollectionInfo/CollectionItemInfo accessibility mapping
 * (CMP-8887) with the native UIKit collections: navigate both halves of a screen with VoiceOver
 * and compare the announcements (e.g. "row 2 of 100", the column announcements, the table
 * boundaries) of the Compose list on the left with the native one on the right.
 */

private const val ComparisonRowCount = 100
private const val MaxColumnCount = 5

internal val AccessibilityCollectionGridComparison = Screen.Example(
    "Grid vs UICollectionView"
) {
    var columns by remember { mutableStateOf(3) }
    Column(Modifier.fillMaxSize()) {
        ColumnStepper(columns = columns, onColumnsChange = { columns = it })
        SideBySide(
            compose = { ComposeGrid(columns) },
            uikit = {
                UIKitView(
                    factory = { ComparisonCollectionView() },
                    update = { it.columns = columns },
                    modifier = Modifier.fillMaxSize(),
                    properties = NativeAccessibilityProperties
                )
            }
        )
    }
}

internal val AccessibilityLazyColumnExample = Screen.Example(
    "List vs UITableView"
) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth()) {
            Header("Lazy column")
            Header("Lazy column with collection info")
        }
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(50) {
                        Text(text = "Hello item $it", modifier = Modifier.fillMaxWidth().padding(16.dp))
                    }
                }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Color.Gray))
            Box(Modifier.weight(1f).fillMaxHeight()) {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(50) {
                        Text(
                            text = "Hello item $it",
                            modifier = Modifier.padding(16.dp).semantics(mergeDescendants = true) {
                                collectionItemInfo = CollectionItemInfo(it, 1, 0, 1)
                                text = AnnotatedString("Hello item $it")
                            })
                    }
                }
            }
        }
    }

}


internal val AccessibilityCollectionListComparison = Screen.Example(
    "List vs UITableView"
) {
    SideBySide(
        compose = { ComposeList(withCollectionInfo = true) },
        uikit = { NativeTable() }
    )
}

internal val AccessibilityPlainListComparison = Screen.Example(
    "No CollectionInfo vs UITableView"
) {
    SideBySide(
        compose = { ComposeList(withCollectionInfo = false) },
        uikit = { NativeTable() }
    )
}

private val NativeAccessibilityProperties = UIKitInteropProperties(
    interactionMode = UIKitInteropInteractionMode.NonCooperative,
    isNativeAccessibilityEnabled = true
)

@Composable
private fun ColumnStepper(columns: Int, onColumnsChange: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(onClick = { onColumnsChange(columns - 1) }, enabled = columns > 1) {
            Text("−")
        }
        Text("Columns: $columns")
        Button(onClick = { onColumnsChange(columns + 1) }, enabled = columns < MaxColumnCount) {
            Text("+")
        }
    }
}

@Composable
private fun SideBySide(
    compose: @Composable () -> Unit,
    uikit: @Composable () -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth()) {
            Header("Compose")
            Header("UIKit")
        }
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight()) { compose() }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Color.Gray))
            Box(Modifier.weight(1f).fillMaxHeight()) { uikit() }
        }
    }
}

@Composable
private fun RowScope.Header(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.subtitle2,
        modifier = Modifier.weight(1f).padding(8.dp)
    )
}

@Composable
private fun ComposeGrid(columns: Int) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .semantics(false) {
                collectionInfo = CollectionInfo(rowCount = ComparisonRowCount, columnCount = columns)
            }
    ) {
        items(ComparisonRowCount) { row ->
            Row(Modifier.fillMaxWidth().height(44.dp)) {
                repeat(columns) { column ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics(mergeDescendants = true) {
                                collectionItemInfo = CollectionItemInfo(row, 1, column, 1)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(gridCellTitle(row, column, columns))
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposeList(withCollectionInfo: Boolean) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (withCollectionInfo) {
                    Modifier.semantics(false) {
                        collectionInfo = CollectionInfo(rowCount = ComparisonRowCount, columnCount = 1)
                    }
                } else {
                    Modifier
                }
            )
    ) {
        items(ComparisonRowCount) { row ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (withCollectionInfo) {
                            Modifier.semantics(mergeDescendants = true) {
                                collectionItemInfo = CollectionItemInfo(row, 1, 0, 1)
                            }
                        } else {
                            Modifier.semantics(mergeDescendants = true) {}
                        }
                    )
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(listItemTitle(row))
                Text(listItemSubtitle(row), style = MaterialTheme.typography.caption)
            }
        }
    }
}

@Composable
private fun NativeTable() {
    UIKitView(
        factory = { ComparisonTableView() },
        modifier = Modifier.fillMaxSize(),
        properties = NativeAccessibilityProperties
    )
}

private fun gridCellTitle(row: Int, column: Int, columns: Int) = "${row * columns + column + 1}"
private fun listItemTitle(row: Int) = "Item ${row + 1}"
private fun listItemSubtitle(row: Int) = "Content ${row + 1}"

private const val CellReuseIdentifier = "Cell"
private const val CellLabelTag = 1L

// The { NSNotFound, 0 } range: the position along a dimension is not announced.
private val NotFoundCellRange: CValue<NSRange> =
    NSMakeRange(loc = NSNotFound.toULong(), len = 0u)

/**
 * A vertically scrolling grid of [ComparisonRowCount] rows with [columns] cells each, laid out
 * by [UICollectionViewFlowLayout].
 *
 * The grid exposes the same collection data as the Compose grid through the data-backed UIKit
 * container API: it is a data table of [ComparisonRowCount] rows and [columns] columns, and the
 * label of each cell, which is the element focused by VoiceOver, is a data table cell with its
 * row/column position (see [GridCellLabel]).
 */
private class ComparisonCollectionView(
    private val flowLayout: UICollectionViewFlowLayout = UICollectionViewFlowLayout().apply {
        minimumInteritemSpacing = 0.0
        minimumLineSpacing = 0.0
    }
) : UICollectionView(frame = CGRectZero.readValue(), collectionViewLayout = flowLayout),
    UIAccessibilityContainerDataTableProtocol {
    // The data source is a weak property of UICollectionView: keep a strong reference.
    private val gridDataSource = GridDataSource()

    var columns: Int = 1
        set(value) {
            if (field == value) return
            field = value
            gridDataSource.columns = value
            reloadData()
            setNeedsLayout()
        }

    init {
        backgroundColor = UIColor.whiteColor
        registerClass(UICollectionViewCell, forCellWithReuseIdentifier = CellReuseIdentifier)
        dataSource = gridDataSource
        accessibilityContainerType = UIAccessibilityContainerTypeDataTable
    }

    override fun accessibilityRowCount(): NSUInteger = ComparisonRowCount.toULong()

    override fun accessibilityColumnCount(): NSUInteger = columns.toULong()

    override fun accessibilityDataTableCellElementForRow(
        row: NSUInteger,
        column: NSUInteger
    ): UIAccessibilityContainerDataTableCellProtocol? {
        if (row >= ComparisonRowCount.toULong() || column >= columns.toULong()) return null
        val indexPath = NSIndexPath.indexPathForItem(
            item = (row.toLong() * columns + column.toLong()),
            inSection = 0
        )
        // Only the visible cells exist: the others are created when scrolled into view.
        return cellForItemAtIndexPath(indexPath)?.contentView?.viewWithTag(CellLabelTag)
            as? GridCellLabel
    }

    override fun layoutSubviews() {
        val width = bounds.useContents { size.width }
        val itemWidth = kotlin.math.floor(width / columns)
        val currentWidth = flowLayout.itemSize.useContents { this.width }
        if (itemWidth > 0 && itemWidth != currentWidth) {
            flowLayout.itemSize = CGSizeMake(itemWidth, 44.0)
            flowLayout.invalidateLayout()
        }
        super.layoutSubviews()
    }
}

private class GridDataSource : NSObject(), UICollectionViewDataSourceProtocol {
    var columns: Int = 1

    override fun collectionView(
        collectionView: UICollectionView,
        numberOfItemsInSection: NSInteger
    ): NSInteger = (ComparisonRowCount * columns).toLong()

    override fun collectionView(
        collectionView: UICollectionView,
        cellForItemAtIndexPath: NSIndexPath
    ): UICollectionViewCell {
        val cell = collectionView.dequeueReusableCellWithReuseIdentifier(
            identifier = CellReuseIdentifier,
            forIndexPath = cellForItemAtIndexPath
        )
        val label = cell.contentView.viewWithTag(CellLabelTag) as? GridCellLabel
            ?: GridCellLabel().also {
                it.setFrame(cell.contentView.bounds)
                it.tag = CellLabelTag
                it.textAlignment = NSTextAlignmentCenter
                it.font = UIFont.systemFontOfSize(14.0)
                it.autoresizingMask =
                    UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
                cell.contentView.addSubview(it)
            }
        val index = cellForItemAtIndexPath.item.toInt()
        label.row = index / columns
        label.column = index % columns
        label.hidesColumn = columns == 1
        label.text = gridCellTitle(label.row, label.column, columns)
        return cell
    }
}

/**
 * The label of a grid cell: the element focused by VoiceOver, so it carries the position of the
 * cell. Like the Compose mapping, a one-column grid does not report the column position.
 */
private class GridCellLabel : UILabel(frame = CGRectZero.readValue()),
    UIAccessibilityContainerDataTableCellProtocol {
    var row: Int = 0
    var column: Int = 0
    var hidesColumn: Boolean = false

    override fun accessibilityRowRange(): CValue<NSRange> = NSMakeRange(row.toULong(), 1u)

    override fun accessibilityColumnRange(): CValue<NSRange> =
        if (hidesColumn) NotFoundCellRange else NSMakeRange(column.toULong(), 1u)
}

/**
 * A table of [ComparisonRowCount] subtitle cells.
 *
 * The table exposes the same collection data as the Compose list with CollectionInfo through the
 * data-backed UIKit container API: a data table of [ComparisonRowCount] rows and 1 column, with
 * [DataTableCell] cells. Like the Compose mapping, the cells of the single column do not report
 * the column position.
 */
private class ComparisonTableView : UITableView(
    frame = CGRectZero.readValue(),
    style = UITableViewStyle.UITableViewStylePlain
), UIAccessibilityContainerDataTableProtocol {
    // The data source is a weak property of UITableView: keep a strong reference.
    private val listDataSource = ListDataSource()

    init {
        dataSource = listDataSource
        accessibilityContainerType = UIAccessibilityContainerTypeDataTable
    }

    override fun accessibilityRowCount(): NSUInteger = ComparisonRowCount.toULong()

    override fun accessibilityColumnCount(): NSUInteger = 1u

    override fun accessibilityDataTableCellElementForRow(
        row: NSUInteger,
        column: NSUInteger
    ): UIAccessibilityContainerDataTableCellProtocol? {
        if (row >= ComparisonRowCount.toULong() || column > 0u) return null
        // Only the visible cells exist: the others are created when scrolled into view.
        return cellForRowAtIndexPath(
            NSIndexPath.indexPathForRow(row = row.toLong(), inSection = 0)
        ) as? DataTableCell
    }
}

/** A table cell carrying its row position. */
private class DataTableCell(reuseIdentifier: String) : UITableViewCell(
    style = UITableViewCellStyle.UITableViewCellStyleDefault,
    reuseIdentifier = reuseIdentifier
), UIAccessibilityContainerDataTableCellProtocol {
    var row: Int = 0

    override fun accessibilityRowRange(): CValue<NSRange> = NSMakeRange(row.toULong(), 1u)

    override fun accessibilityColumnRange(): CValue<NSRange> = NotFoundCellRange
}

private class ListDataSource : NSObject(), UITableViewDataSourceProtocol {
    override fun tableView(tableView: UITableView, numberOfRowsInSection: NSInteger): NSInteger =
        ComparisonRowCount.toLong()

    override fun tableView(
        tableView: UITableView,
        cellForRowAtIndexPath: NSIndexPath
    ): UITableViewCell {
        val cell = tableView.dequeueReusableCellWithIdentifier(CellReuseIdentifier) as? DataTableCell
            ?: DataTableCell(CellReuseIdentifier)
        val row = cellForRowAtIndexPath.row.toInt()
        cell.row = row
        cell.contentConfiguration = UIListContentConfiguration.subtitleCellConfiguration().apply {
            setText(listItemTitle(row))
            setSecondaryText(listItemSubtitle(row))
        }
        return cell
    }
}
