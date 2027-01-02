package com.vplay.android.ui.components

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.vplay.android.data.settings.snapDanmakuPercent
import com.vplay.android.ui.ComposeRobolectricHostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VplaySliderGestureTest {
    @get:Rule(order = 0)
    val host = ComposeRobolectricHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private lateinit var view: View
    private val previews = mutableListOf<Int>()
    private val commits = mutableListOf<Int>()

    private fun showSlider() {
        compose.setContent {
            view = LocalView.current
            MaterialTheme {
                VplaySlider(
                    value = 80f,
                    valueRange = 10f..100f,
                    steps = 17,
                    onValueChange = { previews += snapDanmakuPercent(it, 10, 100, 5) },
                    onValueChangeFinished = { commits += previews.lastOrNull() ?: 80 },
                    modifier = Modifier.testTag("slider"),
                )
            }
        }
    }

    // 直接派发系统触摸事件，保证最后一段位移只随 ACTION_UP 到达。
    private fun gesture(vararg points: Pair<Int, Float>, vertical: Boolean = false) {
        val bounds = compose.onNodeWithTag("slider").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle {
            val start = SystemClock.uptimeMillis()
            points.forEachIndexed { i, (action, fraction) ->
                val x = bounds.left + bounds.width * fraction
                val y = bounds.center.y + if (vertical && i > 0) bounds.height else 0f
                val event = MotionEvent.obtain(start, start + 16L * i, action, x, y, 0)
                try {
                    view.dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
            }
        }
    }

    @Test
    fun releasePreviewsFinalStepBeforeSingleCommit() {
        showSlider()
        gesture(
            MotionEvent.ACTION_DOWN to 0.9f,
            MotionEvent.ACTION_MOVE to 0.12f,
            MotionEvent.ACTION_UP to 0.06f,
        )
        assertEquals(listOf(20, 15), previews)
        assertEquals(listOf(15), commits)
    }

    @Test
    fun fastDragCrossingSlopOnlyOnReleaseCommitsTheFinalStep() {
        showSlider()
        gesture(
            MotionEvent.ACTION_DOWN to 0.8f,
            MotionEvent.ACTION_MOVE to 0.801f,
            MotionEvent.ACTION_UP to 0.06f,
        )
        assertEquals(listOf(15), previews)
        assertEquals(listOf(15), commits)
    }

    @Test
    fun dragEndingOnCurrentTickAndCancelledTouchDoNotCommit() {
        showSlider()
        gesture(MotionEvent.ACTION_DOWN to 0.70f, MotionEvent.ACTION_MOVE to 0.78f, MotionEvent.ACTION_UP to 0.78f)
        gesture(MotionEvent.ACTION_DOWN to 0.80f, MotionEvent.ACTION_CANCEL to 0.06f)
        gesture(MotionEvent.ACTION_DOWN to 0.50f, MotionEvent.ACTION_UP to 0.51f, vertical = true)
        assertEquals(emptyList<Int>(), previews)
        assertEquals(emptyList<Int>(), commits)
    }

    @Test
    fun tapAndVerticalScrollingDoNotCommit() {
        showSlider()
        gesture(MotionEvent.ACTION_DOWN to 0.8f, MotionEvent.ACTION_UP to 0.8f)
        gesture(
            MotionEvent.ACTION_DOWN to 0.5f,
            MotionEvent.ACTION_MOVE to 0.51f,
            MotionEvent.ACTION_UP to 0.52f,
            vertical = true,
        )
        assertEquals(emptyList<Int>(), previews)
        assertEquals(emptyList<Int>(), commits)
    }

    @Test
    fun cancellationKeepsLastPreviewAndReleasesOnce() {
        showSlider()
        gesture(
            MotionEvent.ACTION_DOWN to 0.9f,
            MotionEvent.ACTION_MOVE to 0.12f,
            MotionEvent.ACTION_MOVE to 0.11f,
            MotionEvent.ACTION_CANCEL to 0f,
        )
        assertEquals(listOf(20), previews)
        assertEquals(listOf(20), commits)
    }
}
