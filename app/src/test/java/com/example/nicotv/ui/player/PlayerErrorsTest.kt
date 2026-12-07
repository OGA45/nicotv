package com.example.nicotv.ui.player

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerErrorsTest {
    @Test
    fun decoderInitFailureIsDetectedByErrorCode() {
        val e = PlaybackException("Decoder init failed", null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)
        assertTrue(isDecoderInitFailure(e))
    }

    @Test
    fun otherErrorsAreNotDecoderFailures() {
        val network = PlaybackException("io", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        val parsing = PlaybackException("bad", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
        assertFalse(isDecoderInitFailure(network))
        assertFalse(isDecoderInitFailure(parsing))
    }
}
