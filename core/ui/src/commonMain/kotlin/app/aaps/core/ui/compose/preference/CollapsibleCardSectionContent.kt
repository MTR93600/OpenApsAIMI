/*
 * Copyright 2023 Google LLC
 * Adapted for AAPS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.aaps.core.ui.compose.preference

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.glass.AapsGlass
import app.aaps.core.ui.compose.glass.aapsGlass
import app.aaps.core.ui.compose.glass.aapsGlassRowDivider
import app.aaps.core.ui.compose.glassCardElevation

/**
 * True inside a glass section card: [glassRowDivider] then draws a thin line above each settings row.
 * False everywhere else, so rows outside a card, and every row in the Classic style, are unchanged.
 */
internal val LocalGlassRowDividers = staticCompositionLocalOf { false }

/**
 * The thin line above a settings row inside a glass section card, nothing elsewhere. A hidden row has
 * no height and gets no line.
 */
@Composable
internal fun Modifier.glassRowDivider(): Modifier {
    val glass = AapsTheme.glass
    if (glass == null || !LocalGlassRowDividers.current) return this
    return aapsGlassRowDivider(glass, LocalPreferenceTheme.current.horizontalSpacing)
}

/**
 * Composable for a collapsible card section.
 *
 * In the Glass style ([AapsTheme.glass]) the card is a glass card with [AapsGlass.CardRadius] corners,
 * and its rows are split by thin lines. Click, expand and collapse do not change.
 * This is separated from the LazyListScope extension to avoid cross-module compilation issues
 * with @Composable lambda parameters.
 *
 * @see CollapsibleCardSectionContentPreview
 */
@Composable
fun CollapsibleCardSectionContent(
    title: TextRef,
    summaryItems: List<TextRef> = emptyList(),
    expanded: Boolean,
    onToggle: () -> Unit,
    icon: ImageVector? = null,
    collapsible: Boolean = true,
    content: @Composable () -> Unit
) {
    val theme = LocalPreferenceTheme.current
    val glass = AapsTheme.glass
    val cardModifier = Modifier
        .fillMaxWidth()
        .padding(theme.cardPadding)
    ElevatedCard(
        modifier = if (glass != null) cardModifier.aapsGlass(glass, AapsGlass.CardRadius) else cardModifier,
        shape = if (glass != null) RoundedCornerShape(AapsGlass.CardRadius) else CardDefaults.elevatedShape,
        elevation = if (glass != null) glassCardElevation() else CardDefaults.elevatedCardElevation(defaultElevation = theme.cardElevation),
        colors = if (glass != null) {
            CardDefaults.elevatedCardColors(containerColor = Color.Transparent, contentColor = glass.text1)
        } else {
            CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
        }
    ) {
        Column {
            ClickablePreferenceCategoryHeader(
                title = title,
                summaryItems = summaryItems,
                expanded = expanded,
                onToggle = onToggle,
                insideCard = true,
                icon = icon,
                collapsible = collapsible
            )

            AnimatedVisibility(
                visible = expanded || !collapsible,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column(modifier = Modifier.padding(bottom = theme.cardContentBottomPadding)) {
                    // Glass: the rows of the card are split by thin lines, as in the mockup.
                    CompositionLocalProvider(LocalGlassRowDividers provides (glass != null)) {
                        content()
                    }
                }
            }
        }
    }
}
