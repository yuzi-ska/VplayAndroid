package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessingPipeline
import com.google.common.collect.ImmutableList
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.EmptySampleStream
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class DtsStereoOutputTest {
    @Test fun eachSpeakerMapsToCorrectStereoSideAndCenterIsPresentOnBoth() {
        val processor = DtsStereoAudioProcessor().apply { downmixEnabled = true }
        assertEquals(2, processor.configure(AudioFormat(48000, 6, C.ENCODING_PCM_16BIT)).channelCount)
        processor.flush()
        val expected = arrayOf(intArrayOf(10000, 0), intArrayOf(0, 10000), intArrayOf(7071, 7071),
            intArrayOf(5000, 5000), intArrayOf(7071, 0), intArrayOf(0, 7071))
        for (channel in 0..5) {
            val frame = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder())
            repeat(6) { frame.putShort(if (it == channel) 10000 else 0) }
            frame.flip(); processor.queueInput(frame)
            val output = processor.output.order(ByteOrder.nativeOrder())
            assertEquals(8, output.remaining())
            for (side in 0..1) assertEquals(expected[channel][side] / 32767.0, output.float.toDouble(), 0.00001)
        }
        processor.reset()
    }

    @Test fun otherAudioFormatsAndUnverifiedChannelLayoutsRemainUnchanged() {
        val processor = DtsStereoAudioProcessor()
        val surround = AudioFormat(48000, 6, C.ENCODING_PCM_16BIT)
        assertEquals(AudioFormat.NOT_SET, processor.configure(surround))
        processor.downmixEnabled = true
        for (channels in listOf(1, 2, 7, 8)) assertEquals(AudioFormat.NOT_SET,
            processor.configure(AudioFormat(48000, channels, C.ENCODING_PCM_16BIT)))
        for (encoding in listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT)) assertEquals(AudioFormat.NOT_SET,
            processor.configure(AudioFormat(48000, 6, encoding)))
    }

    @Test fun coherentLoudSignalsRemainLinearWithoutClippingAndResetClearsMode() {
        val processor = DtsStereoAudioProcessor().apply { downmixEnabled = true }
        processor.configure(AudioFormat(48000, 6, C.ENCODING_PCM_16BIT)); processor.flush()
        val samples = shortArrayOf(Short.MAX_VALUE, 30000, 16000, 0, -16000, -30000, Short.MIN_VALUE)
        val bytes = ByteBuffer.allocateDirect(samples.size * 12).order(ByteOrder.nativeOrder())
        for (sample in samples) repeat(6) { bytes.putShort(sample) }; bytes.flip()
        processor.queueInput(bytes)
        val output = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(samples.size * 8, output.remaining())
        for (sample in samples) repeat(2) {
            val expected = sample / (if (sample < 0) 32768.0 else 32767.0) * 2.9142
            assertEquals(expected, output.float.toDouble(), 0.00001)
        }
        processor.reset(); assertFalse(processor.downmixEnabled)
    }

    @Test fun pendingBypassConfigurationDoesNotEraseOrRemapOldPcmBeforeFlush() {
        val processor = DtsStereoAudioProcessor().apply { downmixEnabled = true }
        processor.configure(AudioFormat(48000, 6, C.ENCODING_PCM_16BIT)); processor.flush()
        val frame = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder())
        repeat(6) { frame.putShort(if (it == 2) 10000 else 0) }; frame.flip()
        processor.queueInput(frame)
        processor.downmixEnabled = false
        assertEquals(AudioFormat.NOT_SET, processor.configure(AudioFormat(48000, 6, C.ENCODING_PCM_16BIT)))
        val old = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(8, old.remaining())
        assertEquals(7071.0 / 32767, old.float.toDouble(), 0.00001); assertEquals(7071.0 / 32767, old.float.toDouble(), 0.00001)
        processor.flush(); assertFalse(processor.isActive)
    }

    @Test fun defaultSilenceAndSpeedStagesAcceptIntegerInputBeforeTerminalFloatMix() {
        val mix = DtsStereoAudioProcessor().apply { downmixEnabled = true }
        val chain = DtsStereoProcessorChain(mix)
        chain.applyPlaybackParameters(PlaybackParameters(2f))
        chain.applySkipSilenceEnabled(true)
        val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(chain.audioProcessors))
        assertEquals(AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT), pipeline.configure(AudioFormat(48000, 6, C.ENCODING_PCM_16BIT)))
        pipeline.flush()
        val input = ByteBuffer.allocateDirect(4800 * 12).order(ByteOrder.nativeOrder())
        repeat(4800) { frame -> repeat(6) { input.putShort((12000 * kotlin.math.sin(frame * 0.05)).toInt().toShort()) } }
        input.flip()
        var outputFrames = 0
        fun consumeOutput() {
            val output = pipeline.output.order(ByteOrder.nativeOrder())
            outputFrames += output.remaining() / 8
            while (output.hasRemaining()) assertTrue(output.float.isFinite())
        }
        var inputAttempts = 0
        while (input.hasRemaining() && inputAttempts++ < 100) { pipeline.queueInput(input); consumeOutput() }
        assertFalse("pipeline must consume every source frame", input.hasRemaining())
        pipeline.queueEndOfStream()
        var attempts = 0
        while (!pipeline.isEnded && attempts++ < 100) consumeOutput()
        assertTrue(pipeline.isEnded)
        assertTrue("speed output frames $outputFrames", outputFrames in 2100..2700)
        pipeline.reset()
    }

    @Test fun decoderOutputPrecisionPolicyStillComesFromOriginalSink() {
        val f = SinkFixture()
        val formats = mutableListOf<Format>()
        val sink = DtsStereoAudioSink(f.delegate, f.processor, { format -> formats += format; AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING }) { _, _ -> true }
        val pcmFloat = f.pcm.buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT).build()
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, sink.getFormatSupport(pcmFloat))
        assertTrue(sink.supportsFormat(pcmFloat))
        assertEquals(listOf(pcmFloat, pcmFloat), formats)
    }

    private class SinkFixture {
        val configurations = mutableListOf<Format>()
        var listener: AudioSink.Listener? = null
        var consume = true
        var failConfigure = false
        var releaseCalls = 0
        val delegate = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "configure" -> { if (failConfigure) throw AudioSink.ConfigurationException("route failed", args!![0] as Format)
                    configurations += args!![0] as Format; null }
                "setListener" -> { listener = args!![0] as AudioSink.Listener; null }
                "handleBuffer" -> consume
                "release" -> { releaseCalls++; null }
                else -> null
            }
        } as AudioSink
        val processor = DtsStereoAudioProcessor()
        var stereo = true
        val sink = DtsStereoAudioSink(delegate, processor) { _, _ -> stereo }
        val pcm = Format.Builder().setSampleMimeType("audio/raw").setSampleRate(48000).setChannelCount(6).setPcmEncoding(C.ENCODING_PCM_16BIT).build()
        init {
            sink.setListener(object : AudioSink.Listener {
                override fun onPositionDiscontinuity() = Unit
                override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) = Unit
                override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = Unit
            })
            sink.nextSourceIsDts = true; sink.configure(pcm, 0, null)
        }
    }

    @Test fun routeChangeWaitsUntilPendingBufferCompletesThenRestoresMultichannel() {
        val f = SinkFixture(); assertTrue(f.processor.downmixEnabled)
        val first = ByteBuffer.allocateDirect(12)
        f.consume = false; assertFalse(f.sink.handleBuffer(first, 0, 1))
        f.stereo = false; f.listener!!.onAudioCapabilitiesChanged()
        f.consume = true; assertTrue(f.sink.handleBuffer(first, 0, 1))
        assertEquals(1, f.configurations.size)
        f.sink.handleBuffer(ByteBuffer.allocateDirect(12), 10666, 1)
        assertEquals(2, f.configurations.size); assertFalse(f.processor.downmixEnabled)
    }

    @Test fun pendingNextCodecDoesNotChangeCurrentlyDrainingDtsSource() {
        val f = SinkFixture(); f.sink.nextSourceIsDts = false
        f.listener!!.onAudioCapabilitiesChanged(); f.sink.handleBuffer(ByteBuffer.allocateDirect(12), 0, 1)
        assertTrue(f.processor.downmixEnabled)
        f.sink.configure(f.pcm, 0, null); assertFalse(f.processor.downmixEnabled)
    }

    @Test fun resetDiscardsOldConfigurationAndLateRoutingEvent() {
        val f = SinkFixture(); f.sink.reset(); f.stereo = false
        f.listener!!.onAudioCapabilitiesChanged(); f.sink.handleBuffer(ByteBuffer.allocateDirect(0), 0, 1)
        assertEquals(1, f.configurations.size)
        assertFalse(f.sink.nextSourceIsDts)
    }

    @Test fun routeReconfigurationFailurePreservesCauseInExistingPlaybackErrorType() {
        val f = SinkFixture(); f.stereo = false; f.failConfigure = true; f.listener!!.onAudioCapabilitiesChanged()
        try { f.sink.handleBuffer(ByteBuffer.allocateDirect(12), 0, 1); fail("Expected route failure") }
        catch (e: AudioSink.InitializationException) {
            assertTrue(e.cause is AudioSink.ConfigurationException); assertFalse(e.isRecoverable)
        }
    }

    @Test fun rendererReleaseAlsoReleasesItsPrivateSink() {
        val f = SinkFixture()
        val delegate = Proxy.newProxyInstance(Renderer::class.java.classLoader, arrayOf(Renderer::class.java)) { _, _, _ -> null } as Renderer
        DtsInputRenderer(delegate, f.sink).release()
        assertEquals(1, f.releaseCalls)
    }

    @Test fun rendererReleaseFailureStillReleasesItsPrivateSink() {
        val f = SinkFixture()
        val failure = IllegalStateException("renderer release failed")
        val delegate = Proxy.newProxyInstance(Renderer::class.java.classLoader, arrayOf(Renderer::class.java)) { _, method, _ ->
            if (method.name == "release") throw failure else null
        } as Renderer
        try { DtsInputRenderer(delegate, f.sink).release(); fail("Expected renderer release error") }
        catch (error: IllegalStateException) { assertSame(failure, error) }
        assertEquals(1, f.releaseCalls)
    }

    @Test fun rendererSetsActualSourceBeforeEnableAndClearsItWhenSwitchingCodecOrDisabling() {
        val f = SinkFixture()
        val nativeCalls = mutableListOf<Boolean>()
        val delegate = Proxy.newProxyInstance(Renderer::class.java.classLoader, arrayOf(Renderer::class.java)) { _, method, _ ->
            if (method.name in listOf("enable", "replaceStream", "disable")) nativeCalls += f.sink.nextSourceIsDts
            null
        } as Renderer
        val renderer = DtsInputRenderer(delegate, f.sink)
        val dts = Format.Builder().setSampleMimeType("audio/vnd.dts.hd").build()
        val trueHd = Format.Builder().setSampleMimeType("audio/true-hd").build()
        val stream = EmptySampleStream(); val period = MediaPeriodId("411")
        renderer.enable(RendererConfiguration.DEFAULT, arrayOf(dts), stream, 0, false, false, 0, 0, period)
        renderer.replaceStream(arrayOf(trueHd), stream, 0, 0, period)
        renderer.disable()
        assertEquals(listOf(true, false, false), nativeCalls)
    }
}
