package app.aaps.core.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.aaps.core.data.format.NumberFormat
import app.aaps.core.interfaces.InterfacesStrings
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.dialogs.ValueInputDialog
import app.aaps.core.ui.compose.glass.AapsGlass
import app.aaps.core.ui.compose.glass.AapsGlassTokens
import kotlinx.coroutines.delay
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * A Slider with +/- buttons on each side for fine-grained value control.
 * Optionally displays a clickable value label that opens a dialog for direct input.
 *
 * @param value Current value
 * @param onValueChange Called when value changes
 * @param valueRange The range of values the slider can represent
 * @param step The step size for +/- buttons (default 0.1)
 * @param controlPoints Pairs of (position [0-1], value) to create a non linear slider, if null slider is linear
 * @param showValue Whether to show a clickable value label (default false)
 * @param valueFormat Resource ID for formatting value with unit (e.g., "%1$.1f U" or "%1$d min")
 * @param formatAsInt If true, value is formatted as Int for stringResource (use with %d format strings)
 * @param valueFormat Format for the value (used for dialog and fallback)
 * @param unitLabel Unit label, shown after the value and as the dialog input suffix
 * @param asDuration Render the value as "X h Y min" instead of a plain number. On by default for a minutes [unitLabel].
 * @param dialogLabel Label for the input dialog
 * @param dialogSummary Summary/description for the input dialog
 * @param commitOnRelease If true, a slider drag only shows the new value and calls [onValueChange]
 *   once, when the finger is lifted. Use it where every change has a cost (a preference on a client
 *   is sent to the master). The +/- buttons and the dialog still call [onValueChange] right away.
 * @param modifier Modifier for the Row container
 *
 * @see SliderWithButtonsPreview
 * @see SliderWithButtonsValuePreview
 * @see SliderWithButtonsIntPreview
 * @see SliderWithButtonsNonLinearPreview
 */
// The Slider with a thumb and a track of its own is still marked experimental in Material 3.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SliderWithButtons(
    value: Double,
    onValueChange: (Double) -> Unit,
    valueRange: ClosedFloatingPointRange<Double>,
    step: Double = 0.1,
    controlPoints: List<Pair<Double, Double>>? = null,
    showValue: Boolean = false,
    valueFormatRef: TextRef? = null,
    formatAsInt: Boolean = false,
    valueFormat: NumberFormat = NumberFormat.DECIMAL_1,
    unitLabel: TextRef? = null,
    asDuration: Boolean = unitLabel.isMinutesUnit(),
    dialogLabel: String? = null,
    dialogSummary: String? = null,
    enabled: Boolean = true,
    commitOnRelease: Boolean = false,
    modifier: Modifier = Modifier
) {
    val minValue = valueRange.start
    val maxValue = valueRange.endInclusive
    var showDialog by remember { mutableStateOf(false) }
    // Value under the finger while a drag is running with commitOnRelease, null otherwise
    var dragValue by remember { mutableStateOf<Double?>(null) }
    val shownValue = dragValue ?: value

    // Normalise ControlPoints to ensure % and values are consistent with min & maxValue
    val normalizedControlPoints by remember(controlPoints, minValue, maxValue) {
        mutableStateOf(
            if (controlPoints != null) {
                // check controlPoints are valid
                require(controlPoints.size >= 2) { "At least 2 control points required" }
                require(controlPoints.first().first == 0.0) { "First point must have 0.0 position" }
                require(controlPoints.last().first == 1.0) { "Last point must have 1.0 position" }
                require(controlPoints.map { it.first }.zipWithNext { a, b -> a < b }.all { it }) {
                    "Control points must be in increasing order"
                }
                controlPoints
            } else {
                // linear ControlPoints by default
                listOf(0.0 to minValue, 1.0 to maxValue)
            }
        )
    }

    // Calculate slider position [0.1] from targetValue
    fun valueToPosition(targetValue: Double): Float {
        val clampedValue = targetValue.coerceIn(minValue, maxValue)

        // find the right segment
        for (i in 0 until normalizedControlPoints.size - 1) {
            val (startPos, startValue) = normalizedControlPoints[i]
            val (endPos, endValue) = normalizedControlPoints[i + 1]

            if (clampedValue in startValue..endValue || clampedValue in endValue..startValue) {
                // linear interpolation between the two points
                if (endValue == startValue) return startPos.toFloat()

                val segmentRatio = (clampedValue - startValue) / (endValue - startValue)
                val position = startPos + segmentRatio * (endPos - startPos)
                return position.toFloat()
            }
        }

        // Fallback: linear conversion (should never occur with valid points)
        return ((clampedValue - minValue) / (maxValue - minValue)).toFloat()
    }

    // Convert slider position [0-1] to targetValue
    fun positionToValue(position: Float): Double {
        val clampedPos = position.coerceIn(0f, 1f)
        // find slider segment
        for (i in 0 until normalizedControlPoints.size - 1) {
            val (startPos, startValue) = normalizedControlPoints[i]
            val (endPos, endValue) = normalizedControlPoints[i + 1]

            if (clampedPos in startPos.toFloat()..endPos.toFloat()) {
                // Linear interpolation within segment
                if (endPos == startPos) return startValue

                val segmentRatio = (clampedPos - startPos) / (endPos - startPos)
                return startValue + segmentRatio * (endValue - startValue)
            }
        }
        // Fallback: linear conversion (should never occur with valid points)
        return minValue + clampedPos * (maxValue - minValue)
    }

    // Calculate current position [0-1]
    val currentPosition = valueToPosition(value)
    val currentValue = value.coerceIn(minValue, maxValue)
    val posForCurrent = valueToPosition(currentValue)
    val posForCurrentPlusStep = valueToPosition((currentValue + step).coerceAtMost(maxValue))
    val posForCurrentMinusStep = valueToPosition((currentValue - step).coerceAtLeast(minValue))
    val dynamicStepPosUp = (posForCurrentPlusStep - posForCurrent).coerceAtLeast(0.001f)
    val dynamicStepPosDown = (posForCurrent - posForCurrentMinusStep).coerceAtLeast(0.001f)

    val resolvedUnitLabel = unitLabel?.let { stringResource(it) } ?: ""

    // Use shared formatting function for display text
    val displayText = if (showValue) formatSliderDisplayValue(
        value = shownValue,
        unitLabel = unitLabel,
        valueFormatRef = valueFormatRef,
        formatAsInt = formatAsInt,
        valueFormat = valueFormat,
        asDuration = asDuration
    ) else ""

    // Screen reader text for the +/- buttons. The dialog label is the name of the value being
    // changed, so it is used when it is there; without it only the direction can be said.
    val stepText = formatSliderDisplayValue(
        value = step,
        unitLabel = unitLabel,
        valueFormatRef = valueFormatRef,
        formatAsInt = formatAsInt,
        valueFormat = valueFormat,
        asDuration = asDuration
    )
    // What a screen reader says for the slider. The Slider itself runs on a 0..1 position (it has to,
    // for the non-linear control points), so on its own TalkBack read "37 percent" - where the thumb
    // is, not the value - and had no name for it. The real value is spoken instead.
    val spokenValue = formatSliderDisplayValue(
        value = shownValue,
        unitLabel = unitLabel,
        valueFormatRef = valueFormatRef,
        formatAsInt = formatAsInt,
        valueFormat = valueFormat,
        asDuration = asDuration
    )
    val labelledValueText = dialogLabel?.let { stringResource(InterfacesStrings.confirmation_line, it, displayText) }
    val minusDescription = dialogLabel
        ?.let { stringResource(CoreUiStrings.a11y_min_button_description, it, stepText) }
        ?: stringResource(CoreUiStrings.decrement)
    val plusDescription = dialogLabel
        ?.let { stringResource(CoreUiStrings.a11y_plus_button_description, it, stepText) }
        ?: stringResource(CoreUiStrings.increment)

    BoxWithConstraints(modifier = modifier) {
        val showSlider = maxWidth >= 180.dp

        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Minus button
            RepeatingIconButton(
                onClick = {
                    val newPos = (currentPosition - dynamicStepPosDown).coerceAtLeast(0f)
                    val newValue = positionToValue(newPos)
                    val roundedValue = roundToStep(newValue, step).coerceIn(minValue, maxValue)
                    onValueChange(roundedValue)
                },
                enabled = enabled && value > minValue,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Remove,
                    contentDescription = minusDescription,
                    modifier = Modifier.size(16.dp)
                )
            }

            if (showSlider) {
                // Non-Linear Slider
                val sliderPosition = dragValue?.let { valueToPosition(it) } ?: currentPosition
                val onSliderChange: (Float) -> Unit = { newPos ->
                    val newValue = positionToValue(newPos)
                    val rounded = roundToStep(newValue, step).coerceIn(minValue, maxValue)
                    if (commitOnRelease) dragValue = rounded
                    else onValueChange(rounded)
                }
                val onSliderChangeFinished: () -> Unit = {
                    dragValue?.let { onValueChange(it) }
                    dragValue = null
                }
                val sliderModifier = Modifier
                    .weight(1f)
                    // Replaces the Slider's own semantics with one node. Adding a name with
                    // `semantics` did not work: on a device the name landed on a separate node
                    // next to the SeekBar, merged or not, and TalkBack focused the bare SeekBar
                    // ("37 percent"). A Robolectric test did not show that.
                    // The progress action uses the same 0..1 position as a drag, mapped to a
                    // value through the control points and rounded to the step.
                    .clearAndSetSemantics {
                        dialogLabel?.let { contentDescription = it }
                        stateDescription = spokenValue
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            current = dragValue?.let { valueToPosition(it) } ?: currentPosition,
                            range = 0f..1f
                        )
                        if (enabled) {
                            setProgress { targetPosition ->
                                onValueChange(roundToStep(positionToValue(targetPosition), step).coerceIn(minValue, maxValue))
                                true
                            }
                        } else disabled()
                    }
                val glass = AapsTheme.glass
                if (glass != null) {
                    // Glass: a thin violet track and a white round thumb, as in the mockup.
                    //
                    // Material3 1.13 dropped the Slider that takes a value together with a thumb and
                    // a track, so the glass one keeps the position in a SliderState. The state is
                    // written on every composition, as the Material3 Slider does with its own state:
                    // `sliderPosition` stays the only truth, and a drag reaches it through
                    // `onSliderChange`.
                    val glassSliderState = remember { SliderState(value = sliderPosition) }
                    glassSliderState.value = sliderPosition
                    Slider(
                        state = glassSliderState,
                        onValueChange = onSliderChange,
                        modifier = sliderModifier,
                        enabled = enabled,
                        onValueChangeFinished = onSliderChangeFinished,
                        thumb = { GlassSliderThumb(enabled) },
                        track = { state -> GlassSliderTrack(glass, state.value, enabled) }
                    )
                } else {
                    Slider(
                        value = sliderPosition,
                        onValueChange = onSliderChange,
                        onValueChangeFinished = onSliderChangeFinished,
                        enabled = enabled,
                        valueRange = 0f..1f,
                        modifier = sliderModifier
                    )
                }
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }

            // Plus button
            RepeatingIconButton(
                onClick = {
                    val newPos = (currentPosition + dynamicStepPosUp).coerceAtMost(1f)
                    val newValue = positionToValue(newPos)
                    val roundedValue = roundToStep(newValue, step).coerceIn(minValue, maxValue)
                    onValueChange(roundedValue)
                },
                enabled = enabled && value < maxValue,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = plusDescription,
                    modifier = Modifier.size(16.dp)
                )
            }

            // Optional clickable value label
            if (showValue) {
                Text(
                    text = displayText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.End,
                    modifier = Modifier
                        .widthIn(min = 70.dp)
                        // Opens the input dialog. Said as "Max bolus: 3 U, button" rather than a bare "3 U".
                        .then(if (enabled) Modifier.clickable(role = Role.Button) { showDialog = true } else Modifier)
                        .then(
                            if (labelledValueText != null) Modifier.semantics { contentDescription = labelledValueText }
                            else Modifier
                        )
                        .padding(start = 4.dp)
                )
            }
        }
    }

    // Value input dialog
    if (showDialog && enabled) {
        ValueInputDialog(
            currentValue = value,
            valueRange = valueRange,
            step = step,
            label = dialogLabel,
            summary = dialogSummary,
            unitLabel = unitLabel,
            asDuration = asDuration,
            valueFormat = valueFormat,
            onValueConfirm = onValueChange,
            onDismiss = { showDialog = false }
        )
    }
}

/** The thumb of the Glass slider: a white circle with a soft shadow. */
@Composable
private fun GlassSliderThumb(enabled: Boolean) {
    Box(
        modifier = Modifier
            .size(AapsGlass.SliderThumbSize)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .shadow(AapsGlass.ThumbShadow, CircleShape)
            .background(AapsGlass.thumb, CircleShape)
    )
}

/**
 * The track of the Glass slider: [AapsGlassTokens.track] for the empty part and a violet gradient up
 * to [fraction] (0..1, the slider runs on a 0..1 position).
 */
@Composable
private fun GlassSliderTrack(tokens: AapsGlassTokens, fraction: Float, enabled: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(AapsGlass.SliderTrackHeight)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .drawBehind {
                val radius = CornerRadius(size.height / 2f)
                drawRoundRect(color = tokens.track, cornerRadius = radius)
                val filled = size.width * fraction.coerceIn(0f, 1f)
                if (filled > 0f) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(listOf(AapsGlass.accentStart, AapsGlass.sliderActiveEnd), endX = filled),
                        size = Size(filled, size.height),
                        cornerRadius = radius
                    )
                }
            }
    )
}

/** Material's opacity for a control that is turned off. */
private const val DISABLED_ALPHA = 0.38f

internal fun roundToStep(value: Double, step: Double): Double {
    val scaled = (value / step).roundToInt() * step
    // Fix floating point precision errors (e.g., 6.1000000000005 -> 6.1)
    val decimals = step.toString().substringAfter('.', "").length
    val factor = 10.0.pow(decimals.toDouble())
    return (scaled * factor).roundToLong() / factor
}

/**
 * An icon button that repeats its onClick action while being held down.
 * Speed increases progressively the longer the button is held.
 */
@Composable
fun RepeatingIconButton(
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    initialDelayMs: Long = 500L,
    maxDelayMs: Long = 200L,
    minDelayMs: Long = 50L,
    accelerationFactor: Float = 0.8f,
    content: @Composable () -> Unit
) {
    var isPressed by remember { mutableStateOf(false) }
    val currentOnClick by rememberUpdatedState(onClick)
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(isPressed, enabled) {
        if (isPressed && enabled) {
            delay(initialDelayMs)
            var currentDelay = maxDelayMs.toFloat()
            while (isPressed && enabled) {
                currentOnClick()
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                delay(currentDelay.toLong())
                currentDelay = (currentDelay * accelerationFactor).coerceAtLeast(minDelayMs.toFloat())
            }
        }
    }

    FilledTonalIconButton(
        onClick = {
            onClick()
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        },
        enabled = enabled,
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                isPressed = true
                waitForUpOrCancellation()
                isPressed = false
            }
        }
    ) {
        content()
    }
}
