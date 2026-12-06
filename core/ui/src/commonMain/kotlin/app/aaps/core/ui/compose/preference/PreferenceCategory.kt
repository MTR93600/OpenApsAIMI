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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.glass.AapsGlassTokens

/**
 * A category title above a group of settings.
 *
 * In the Glass style it is the small label of the mockup that sits above a glass card: small, bold,
 * with wide letter spacing, in [AapsGlassTokens.text3]. The words are not put in capitals, because
 * changing the case of a translated text breaks some languages.
 *
 * @see PreferenceCategoryPreview
 */
@Composable
fun PreferenceCategory(title: @Composable () -> Unit, modifier: Modifier = Modifier) {
    val glass = AapsTheme.glass
    BasicPreference(
        textContainer = {
            val theme = LocalPreferenceTheme.current
            Box(
                modifier = Modifier.padding(theme.categoryPadding),
                contentAlignment = Alignment.CenterStart,
            ) {
                val color = glass?.text3 ?: theme.categoryColor
                val style = if (glass != null) glassCategoryLabelStyle() else theme.categoryTextStyle
                CompositionLocalProvider(LocalContentColor provides color) {
                    ProvideTextStyle(value = style, content = title)
                }
            }
        },
        modifier = modifier,
    )
}

/** The small category label of the Glass style. */
@Composable
private fun glassCategoryLabelStyle(): TextStyle =
    MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = GlassCategoryLetterSpacing)

/** Wide letter spacing of the mockup category label (0.08 em). */
private val GlassCategoryLetterSpacing = 0.08.em
