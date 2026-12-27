package io.pocketosc.ui

import androidx.annotation.RequiresApi
import io.github.neoruaa.glasmio.glass.LiquidMenuSpring
import io.github.neoruaa.glasmio.glass.LiquidMenuSpringSpec
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.tanh

/**
 * Adapts the acceleration response of Glasmio's NavigationTabMotion and IosLoupeMotion
 * (NEORUAA, Apache-2.0) to an externally driven pager. Only the shape has inertia.
 * Coordinates are in dp, so screen density and page width do not change the feel.
 */
@RequiresApi(33)
internal class TabFlex(initial: Float) {
    private val longitudinal = LiquidMenuSpring(.001f, .012f)
    private val transverse = LiquidMenuSpring(.001f, .012f)
    private val offset = LiquidMenuSpring(.025f, .2f)
    private var position = initial
    private var velocity = 0f
    private var acceleration = 0f

    data class Frame(val along: Float = 1f, val across: Float = 1f, val drift: Float = 0f)

    fun reset(center: Float) {
        position = center
        velocity = 0f
        acceleration = 0f
        longitudinal.reset(0f)
        transverse.reset(0f)
        offset.reset(0f)
    }

    /** Return the next render transform, or null when we can stop requesting frames. */
    fun step(center: Float, length: Float, tracking: Boolean, seconds: Float): Frame? {
        val dt = seconds.coerceIn(.001f, .1f)
        // Match Glasmio's per-60 Hz low pass at any refresh rate. Both directions
        // flatten on acceleration and spring upright when the finger brakes.
        val weight = 1f - .7f.pow(60f * dt)
        val distance = (center - position) * weight
        position += distance
        val next = velocity + (distance / dt - velocity) * weight
        acceleration += ((abs(next) - abs(velocity)) / dt - acceleration) * weight
        velocity = next
        val moving = abs(center - position) > .012f || abs(velocity) > .1f || abs(acceleration) > 2f
        if (!moving && longitudinal.isSettled && transverse.isSettled && offset.isSettled) {
            reset(center)
            return null
        }
        val amount = if (moving) tanh(acceleration / 2500f) else 0f
        val spec = if (tracking) Tracking else Release
        val stretch = amount * if (amount > 0f) .21f else .19f
        // Hold the leading edge near the finger, including through a reversal.
        longitudinal.target(stretch, spec)
        transverse.target(-amount * if (amount > 0f) .23f else .16f, spec)
        offset.target(-stretch * sign(velocity) * length * .42f, spec)
        longitudinal.advance(dt)
        transverse.advance(dt)
        offset.advance(dt)
        return Frame(1f + longitudinal.value, 1f + transverse.value, offset.value)
    }

    private companion object {
        val Tracking = LiquidMenuSpringSpec(.8f, .40f)
        val Release = LiquidMenuSpringSpec(.72f, .36f)
    }
}
