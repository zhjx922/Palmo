package io.github.zhjx922.palmo.mouse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ImuRecorderTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun recordsSamplesAndEventsInArrivalOrder() {
        val recorder = ImuRecorder(File(folder.root, "recordings"))
        assertFalse(recorder.isRecording)
        val file = recorder.start(listOf("first line", "second line"))
        assertNotNull(file)
        assertTrue(recorder.isRecording)

        recorder.gyro(1000L, 0.001f, -0.002f, 0.003f)
        recorder.accel(1500L, 0.1f, 0.4f, 9.8f)
        recorder.event("left_down")
        recorder.accel(3500L, 0.2f, 0.5f, 9.7f)
        assertEquals(file, recorder.stop())
        assertFalse(recorder.isRecording)

        assertEquals(
            listOf(
                "# first line",
                "# second line",
                "G,1000,0.001,-0.002,0.003",
                "A,1500,0.1,0.4,9.8",
                // 事件用最近一个采样的时间戳，和传感器数据在同一条时间线上
                "E,1500,left_down",
                "A,3500,0.2,0.5,9.7",
            ),
            file!!.readLines(),
        )
    }

    @Test
    fun aRecordingCanBeReplayedIntoTheTracker() {
        val recorder = ImuRecorder(folder.root)
        val file = recorder.start(emptyList())!!
        var t = 1_000_000_000L
        repeat(600) {
            recorder.gyro(t - 400_000L, 0f, 0f, 0f)
            recorder.accel(t, 0.1f, 0.4f, 9.8f)
            t += 2_151_463L
        }
        recorder.event("left_down")
        recorder.stop()

        var moves = 0
        val tracker = DeskMotionTracker { _, _, _ -> moves++ }
        val result = file.inputStream().use { ImuReplay.run(it, tracker) }
        assertEquals(600, result.samples)
        assertEquals(listOf("left_down"), result.events)
        assertEquals(DeskMotionTracker.State.REST, tracker.state)
        assertEquals(0, moves)
    }

    @Test
    fun nothingIsWrittenWhenNotRecording() {
        val recorder = ImuRecorder(folder.root)
        recorder.accel(1L, 0f, 0f, 9.8f)
        recorder.event("left_down")
        assertNull(recorder.stop())
        assertTrue(folder.root.listFiles().isNullOrEmpty())
    }

    @Test
    fun anUnwritableDirectoryIsReportedNotThrown() {
        val blocker = folder.newFile("not-a-directory")
        val recorder = ImuRecorder(File(blocker, "recordings"))
        assertNull(recorder.start(listOf("x")))
        assertFalse(recorder.isRecording)
    }
}
