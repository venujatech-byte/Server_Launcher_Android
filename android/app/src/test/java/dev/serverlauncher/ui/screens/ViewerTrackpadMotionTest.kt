package dev.serverlauncher.ui.screens

import org.junit.Assert.*
import org.junit.Test

class ViewerTrackpadMotionTest {
    @Test fun coalescesBusyAndPacedMotionAndNeverFlushesAfterRelease() {
        val motion = ViewerTrackpadMotion(1600,900)
        val admitted = checkNotNull(motion.begin(400,90))
        val sent = mutableListOf<ViewerPointerPoint>()
        fun issue(point: ViewerPointerPoint) = sent.add(point)
        assertNull(motion.move(admitted,10f,5f,1L) { false })
        assertEquals(ViewerPointerPoint(860u,500u),motion.move(admitted,5f,0f,2L,::issue))
        assertNull(motion.move(admitted,1f,1f,20L,::issue))
        assertEquals(ViewerPointerPoint(872u,480u),motion.move(admitted,2f,-3f,36L,::issue))
        assertNull(motion.move(admitted,10f,0f,40L,::issue))
        motion.end(admitted)
        assertNull(motion.move(admitted,1f,0f,100L,::issue))
        val next = checkNotNull(motion.begin(400,90))
        assertEquals(ViewerPointerPoint(876u,480u),motion.move(next,1f,0f,100L,::issue))
        assertEquals(listOf(ViewerPointerPoint(860u,500u),ViewerPointerPoint(872u,480u),ViewerPointerPoint(876u,480u)),sent)
    }

    @Test fun resizeOrFocusRetiresTheExactGestureAndBoundsTheNewCoordinates() {
        val motion = ViewerTrackpadMotion(1200,800)
        motion.aim(ViewerPointerPoint(10u,15u))
        val old = checkNotNull(motion.begin(100,80))
        motion.end() // The old pad layout or foreground visit no longer owns input.
        val fresh = checkNotNull(motion.begin(200,40))
        assertNull(motion.move(old,10f,10f,1L) { error("Old geometry dispatched") })
        motion.end(old)
        assertNull(motion.move(fresh,Float.NaN,1f,1L) { error("Bad delta dispatched") })
        assertEquals(ViewerPointerPoint(16u,35u),motion.move(fresh,1f,1f,1L) { true })
        assertEquals(ViewerPointerPoint(0u,799u),motion.move(fresh,-999f,999f,35L) { true })
    }
}
