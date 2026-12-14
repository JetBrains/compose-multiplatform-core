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

package androidx.compose.mpp.demo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.Button
import androidx.compose.material.Card
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Scaffold
import androidx.compose.material.Tab
import androidx.compose.material.TabRow
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * A local test environment for the CollectionInfo/CollectionItemInfo accessibility semantics
 * mapping (CMP-8887). Enable VoiceOver and check that the item positions ("row n of m") are
 * announced when the cards are focused, on the different collection layouts of the tab bar.
 * The comparison screens put the Compose collections side by side with the native UIKit ones.
 */
val AccessibilityCollectionInfoExample = Screen.Selection(
    "Accessibility CollectionInfo example",
    Screen.Example("Compose layouts") {
        CollectionInfoExample()
    },
    AccessibilityCollectionGridComparison,
    AccessibilityCollectionListComparison,
    AccessibilityPlainListComparison,
    AccessibilityLazyColumnExample
)

private enum class CollectionLayout(val title: String) {
    LIST("List"),
    GRID("Grid"),
    HORIZONTAL("Horizontal")
}


@Composable
private fun CollectionInfoExample() {
    var layout by remember { mutableStateOf(CollectionLayout.LIST) }
    Scaffold(
        bottomBar = {
            TabRow(selectedTabIndex = layout.ordinal) {
                CollectionLayout.values().forEach { item ->
                    Tab(
                        selected = layout == item,
                        onClick = { layout = item },
                        text = { Text(item.title) }
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (layout) {
                CollectionLayout.LIST -> LongListExample()
                CollectionLayout.GRID -> GridExample()
                CollectionLayout.HORIZONTAL -> HorizontalListExample()
            }
        }
    }
}

@Composable
private fun LongListExample() {
    val items = (1..100).map { "Card $it" }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp)) {
            Button(onClick = { scope.launch { listState.scrollToItem(90) } }) {
                Text("Jump to card 90")
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .semantics(false) { collectionInfo = CollectionInfo(items.count(), 1) }
        ) {
            itemsIndexed(items) { index, title ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp)
                        .semantics(mergeDescendants = true) {
                            collectionItemInfo = CollectionItemInfo(index, 1, 0, 1)
                        },
                    elevation = 4.dp
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(title, style = MaterialTheme.typography.h6)
                        Text("$title content", style = MaterialTheme.typography.body2)
                    }
                }
            }
        }
    }
}

@Composable
private fun GridExample() {
    val items = (1..60).map { "Cell $it" }
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier
            .fillMaxSize()
            .semantics(false) { collectionInfo = CollectionInfo(rowCount = 20, columnCount = 3) }
    ) {
        gridItemsIndexed(items) { index, title ->
            Card(
                modifier = Modifier
                    .padding(8.dp)
                    .semantics(mergeDescendants = true) {
                        collectionItemInfo = CollectionItemInfo(
                            rowIndex = index / 3,
                            rowSpan = 1,
                            columnIndex = index % 3,
                            columnSpan = 1
                        )
                    },
                elevation = 4.dp
            ) {
                Text(title, modifier = Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
private fun HorizontalListExample() {
    val items = (1..50).map { "Card $it" }
    LazyRow(
        modifier = Modifier
            .fillMaxSize()
            .semantics(false) { collectionInfo = CollectionInfo(1, items.count()) }
    ) {
        itemsIndexed(items) { index, title ->
            Card(
                modifier = Modifier
                    .width(160.dp)
                    .padding(8.dp)
                    .semantics(mergeDescendants = true) {
                        collectionItemInfo = CollectionItemInfo(0, 1, index, 1)
                    },
                elevation = 4.dp
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(title, style = MaterialTheme.typography.h6)
                    Text("Column $index", style = MaterialTheme.typography.body2)
                }
            }
        }
    }
}
