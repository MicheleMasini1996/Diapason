package it.michele.diapason

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import it.michele.diapason.audio.player.StreamClock
import it.michele.diapason.audio.player.TakeLayer
import it.michele.diapason.audio.player.TakeVoice
import it.michele.diapason.audio.player.VoiceMixAudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Several takes heard together over the song (e.g. a harmony over the lead), each at its own volume. */
@UnstableApi
class VoiceLayersTest {

    /** Mixes 100 frames of a mono song where every sample is [song], and returns the first output sample. */
    private fun mix(song: Short, layers: List<TakeLayer>, songRate: Int = 48_000): Int {
        val mixer = VoiceMixAudioProcessor(StreamClock())
        mixer.configure(AudioProcessor.AudioFormat(songRate, 1, C.ENCODING_PCM_16BIT))
        mixer.flush(AudioProcessor.StreamMetadata.DEFAULT)
        mixer.takes = layers
        val input = ByteBuffer.allocateDirect(200).order(ByteOrder.nativeOrder())
        repeat(100) { input.putShort(song) }
        input.flip()
        mixer.queueInput(input)
        return mixer.output.order(ByteOrder.nativeOrder()).getShort(0).toInt()
    }

    private fun take(value: Short, rate: Int = 48_000) = TakeVoice("t$value", ShortArray(1_000) { value }, takeRate = rate, songRate = rate, startFrame = 0)

    @Test
    fun takesAreAddedOnTopOfEachOtherWithTheirOwnVolumes() {
        assertEquals(1_000, mix(1_000, emptyList()))
        assertEquals(1_000 + 1_000, mix(1_000, listOf(TakeLayer(take(2_000), 0.5f))))
        assertEquals(1_000 + 1_000 + 750, mix(1_000, listOf(TakeLayer(take(2_000), 0.5f), TakeLayer(take(3_000), 0.25f))))
    }

    @Test
    fun aTakeForAnotherSampleRateIsLeftOut() {
        assertEquals(1_000, mix(1_000, listOf(TakeLayer(take(2_000, rate = 44_100), 1f))))
    }

    @Test
    fun loudVoicesTogetherAreSoftenedInsteadOfClipped() {
        val sum = 20_000 + 9_500 // about 0.9 of full scale
        val out = mix(20_000, listOf(TakeLayer(take(9_500), 1f)))
        assertTrue("softened: $out", out in 28_000 until sum)
        assertEquals(32_767, mix(30_000, listOf(TakeLayer(take(30_000), 1f), TakeLayer(take(30_000), 1f))))
    }
}
