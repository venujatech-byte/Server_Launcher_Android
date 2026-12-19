package dev.serverlauncher.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class ConsoleLiveStreamsTest {
    @Test fun selectsOneExistingStreamWithoutMixingOrMutatingEitherStream() {
        val out = "first\nsecond"
        val error = "separate error"
        assertEquals(ConsoleLiveStreams(out,error,null),selectConsoleLiveStreams(out,error,ConsoleLiveStream.All))
        assertEquals(ConsoleLiveStreams(out,"",null),selectConsoleLiveStreams(out,error,ConsoleLiveStream.Output))
        assertEquals(ConsoleLiveStreams("",error,null),selectConsoleLiveStreams(out,error,ConsoleLiveStream.Errors))
    }

    @Test fun waitingForTheSelectedStreamIsNotAnEmptyRun() {
        for (choice in ConsoleLiveStream.entries) {
            assertEquals(ConsoleLiveEmpty.Waiting,selectConsoleLiveStreams("","",choice).empty)
        }
        assertEquals(ConsoleLiveEmpty.NoStderr,selectConsoleLiveStreams("progress","",ConsoleLiveStream.Errors).empty)
        assertEquals(ConsoleLiveEmpty.NoStdout,selectConsoleLiveStreams("","warning",ConsoleLiveStream.Output).empty)
        assertEquals(null,selectConsoleLiveStreams("","warning",ConsoleLiveStream.All).empty)
    }
}
