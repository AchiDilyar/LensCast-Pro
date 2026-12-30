package com.opencode.multilensipcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusExposureLogicTest {

    @Test
    fun singleTapShowsOverlayUnlockedAtBaselineExposure() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)

        val t = sm.onSingleTap()

        assertTrue(t.overlayVisible)
        assertFalse(t.exposureLocked)
        assertEquals(0, t.currentExposure)
        assertFalse(t.exposureChanged)
        assertFalse(t.lockChanged)
        assertTrue(t.shouldScheduleAutoHide)
        assertFalse(t.shouldSettleLockedAlpha)
    }

    @Test
    fun longPressOnVisibleFocusBoxLocksExposureAndPreservesAdjustedEv() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)
        sm.onSingleTap()
        val evDrag = sm.onExposureDragChanged(5)
        assertTrue(evDrag.exposureChanged)
        assertEquals(5, evDrag.currentExposure)

        val lock = sm.onLongPressFocusBox()

        assertTrue(lock.overlayVisible)
        assertTrue(lock.exposureLocked)
        assertEquals(5, lock.currentExposure)
        assertFalse(lock.exposureChanged)
        assertTrue(lock.lockChanged)
        assertFalse(lock.shouldScheduleAutoHide)
        assertTrue(lock.shouldSettleLockedAlpha)
    }

    @Test
    fun longPressWhenOverlayHiddenDoesNotLock() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)

        val lock = sm.onLongPressFocusBox()

        assertFalse(lock.overlayVisible)
        assertFalse(lock.exposureLocked)
        assertFalse(lock.lockChanged)
    }

    @Test
    fun autoHideIsIgnoredWhileExposureLocked() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)
        sm.onSingleTap()
        sm.onExposureDragChanged(-4)
        sm.onLongPressFocusBox()

        val autoHide = sm.onAutoHide()

        assertTrue(autoHide.overlayVisible)
        assertTrue(autoHide.exposureLocked)
        assertEquals(-4, autoHide.currentExposure)
    }

    @Test
    fun draggingExposureWhileLockedKeepsLockAndSettlesBackToLockedAlpha() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)
        sm.onSingleTap()
        sm.onLongPressFocusBox()

        val drag = sm.onExposureDragChanged(7)
        assertTrue(drag.overlayVisible)
        assertTrue(drag.exposureLocked)
        assertEquals(7, drag.currentExposure)
        assertTrue(drag.exposureChanged)

        val end = sm.onExposureDragEnded()
        assertTrue(end.overlayVisible)
        assertTrue(end.exposureLocked)
        assertEquals(7, end.currentExposure)
        assertFalse(end.shouldScheduleAutoHide)
        assertTrue(end.shouldSettleLockedAlpha)
    }

    @Test
    fun tapElsewhereWhileLockedUnlocksRestoresZeroAndSchedulesAutoHide() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)
        sm.onSingleTap()
        sm.onExposureDragChanged(6)
        sm.onLongPressFocusBox()

        val tap = sm.onSingleTap()

        assertTrue(tap.overlayVisible)
        assertFalse(tap.exposureLocked)
        assertEquals(0, tap.currentExposure)
        assertTrue(tap.exposureChanged)
        assertTrue(tap.lockChanged)
        assertTrue(tap.shouldScheduleAutoHide)
        assertFalse(tap.shouldSettleLockedAlpha)
    }

    @Test
    fun unlockedExposureAdjustmentRestoresToZeroOnNextTapWhileVisible() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)
        sm.onSingleTap()
        sm.onExposureDragChanged(-5)
        val dragEnd = sm.onExposureDragEnded()
        assertTrue(dragEnd.shouldScheduleAutoHide)
        assertFalse(dragEnd.exposureLocked)

        val tap = sm.onSingleTap()

        assertTrue(tap.overlayVisible)
        assertFalse(tap.exposureLocked)
        assertEquals(0, tap.currentExposure)
        assertTrue(tap.exposureChanged)
        assertFalse(tap.lockChanged)
        assertTrue(tap.shouldScheduleAutoHide)
    }

    @Test
    fun unlockedExposureAdjustmentRestoresToZeroOnNextTapAfterAutoHide() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)
        sm.onSingleTap()
        sm.onExposureDragChanged(8)
        sm.onExposureDragEnded()

        val hidden = sm.onAutoHide()
        assertFalse(hidden.overlayVisible)
        assertFalse(hidden.exposureLocked)
        // Adjusted EV remains active until user taps elsewhere.
        assertEquals(8, hidden.currentExposure)

        val nextTap = sm.onSingleTap()
        assertTrue(nextTap.overlayVisible)
        assertFalse(nextTap.exposureLocked)
        assertEquals(0, nextTap.currentExposure)
        assertTrue(nextTap.exposureChanged)
        assertFalse(nextTap.lockChanged)
        assertTrue(nextTap.shouldScheduleAutoHide)
    }

    @Test
    fun softHidePreservesLockedOverlayWhileForceHideClearsLock() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)
        sm.onSingleTap()
        sm.onExposureDragChanged(3)
        sm.onLongPressFocusBox()

        val softHide = sm.onHideOverlay(force = false)
        assertTrue(softHide.overlayVisible)
        assertTrue(softHide.exposureLocked)
        assertFalse(softHide.lockChanged)
        assertEquals(3, softHide.currentExposure)

        val forceHide = sm.onHideOverlay(force = true)
        assertFalse(forceHide.overlayVisible)
        assertFalse(forceHide.exposureLocked)
        assertTrue(forceHide.lockChanged)
    }

    @Test
    fun softHideWhileUnlockedHidesOverlayButStillRestoresEvOnNextTap() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)
        sm.onSingleTap()
        sm.onExposureDragChanged(-6)

        val softHide = sm.onHideOverlay(force = false)
        assertFalse(softHide.overlayVisible)
        assertFalse(softHide.exposureLocked)
        assertEquals(-6, softHide.currentExposure)

        val nextTap = sm.onSingleTap()
        assertTrue(nextTap.overlayVisible)
        assertEquals(0, nextTap.currentExposure)
        assertTrue(nextTap.exposureChanged)
    }

    @Test
    fun longPressWorksEvenWithoutExposureCompensationRange() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = null, max = null, current = 0)
        sm.onSingleTap()

        val lock = sm.onLongPressFocusBox()
        assertTrue(lock.overlayVisible)
        assertTrue(lock.exposureLocked)
        assertTrue(lock.lockChanged)

        val tap = sm.onSingleTap()
        assertTrue(tap.overlayVisible)
        assertFalse(tap.exposureLocked)
        assertTrue(tap.lockChanged)
        assertFalse(tap.exposureChanged)
    }

    @Test
    fun repeatedLongPressWhileAlreadyLockedDoesNotReEmitLockChanged() {
        val sm = FocusExposureStateMachine()
        sm.configureExposure(min = -12, max = 12, current = 0)
        sm.onSingleTap()
        assertTrue(sm.onLongPressFocusBox().lockChanged)

        val secondLongPress = sm.onLongPressFocusBox()
        assertTrue(secondLongPress.overlayVisible)
        assertTrue(secondLongPress.exposureLocked)
        assertFalse(secondLongPress.lockChanged)
        assertTrue(secondLongPress.shouldSettleLockedAlpha)
    }
}
