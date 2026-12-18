package com.vplay.android.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioMixingUtil
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SampleStream
import java.nio.ByteBuffer

/** 创建时间：2026-10-07 21:30:00。仅为 DTS 软解在双声道设备上提供明确的 5.1 下混。 */
internal fun createPlaybackRenderersFactory(context: Context): DefaultRenderersFactory =
    object : DefaultRenderersFactory(context) {
        private var audioOutputPlaybackParams = false

        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink? {
            audioOutputPlaybackParams = enableAudioOutputPlaybackParams
            return super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)
        }

        override fun buildAudioRenderers(
            context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler,
            eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
        ) {
            super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector,
                enableDecoderFallback, audioSink, eventHandler, eventListener, out)
            val index = out.indexOfFirst { it is FfmpegAudioRenderer }
            if (index < 0) return
            // 平台 Renderer 继续使用原 Sink。扩展独立拥有 PCM 处理与源类型，避免影响平台解码。
            val processor = DtsStereoAudioProcessor()
            val delegate = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(true)
                .setEnableAudioOutputPlaybackParameters(audioOutputPlaybackParams)
                .setAudioProcessorChain(DtsStereoProcessorChain(processor)).build()
            val manager = context.getSystemService(AudioManager::class.java)
            val sink = DtsStereoAudioSink(delegate, processor, audioSink::getFormatSupport) { attributes, preferred ->
                val devices = when {
                    preferred != null -> listOf(preferred)
                    Build.VERSION.SDK_INT >= 33 -> manager.getAudioDevicesForAttributes(attributes.platformAudioAttributes)
                    // 老系统无法查询当前媒体路由：仅在全部已连接设备都确定为双声道时处理。
                    else -> manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
                }
                devices.isNotEmpty() && devices.all { device ->
                    val counts = device.channelCounts
                    counts.isNotEmpty() && counts.all { it in 1..2 }
                }
            }
            // FfmpegAudioRenderer 是 final；通过 Renderer 的流生命周期传入实际源类型。
            out[index] = DtsInputRenderer(FfmpegAudioRenderer(eventHandler, eventListener, sink), sink)
        }
    }

internal class DtsInputRenderer(private val renderer: Renderer, private val sink: DtsStereoAudioSink) : Renderer by renderer {
    override fun enable(configuration: RendererConfiguration, formats: Array<out Format>, stream: SampleStream,
        positionUs: Long, joining: Boolean, mayRenderStartOfStream: Boolean, startPositionUs: Long,
        offsetUs: Long, mediaPeriodId: MediaPeriodId) {
        sink.nextSourceIsDts = formats.isNotEmpty() && formats.all { it.sampleMimeType == MimeTypes.AUDIO_DTS || it.sampleMimeType == MimeTypes.AUDIO_DTS_HD }
        renderer.enable(configuration, formats, stream, positionUs, joining, mayRenderStartOfStream, startPositionUs, offsetUs, mediaPeriodId)
    }
    override fun replaceStream(formats: Array<out Format>, stream: SampleStream, startPositionUs: Long,
        offsetUs: Long, mediaPeriodId: MediaPeriodId) {
        sink.nextSourceIsDts = formats.isNotEmpty() && formats.all { it.sampleMimeType == MimeTypes.AUDIO_DTS || it.sampleMimeType == MimeTypes.AUDIO_DTS_HD }
        renderer.replaceStream(formats, stream, startPositionUs, offsetUs, mediaPeriodId)
    }
    override fun disable() {
        sink.nextSourceIsDts = false
        renderer.disable()
    }
    override fun release() {
        // 扩展拥有独立 Sink；DecoderAudioRenderer 的 reset 不释放路由/空间音频监听。
        try { renderer.release() } finally { sink.release() }
    }
}

/** 下混放在整数 PCM 的静音/变速处理之后，避免浮点结果被转回整数而提前削波。 */
internal class DtsStereoProcessorChain(processor: DtsStereoAudioProcessor) : DefaultAudioSink.DefaultAudioProcessorChain(processor) {
    private val stages: Array<AudioProcessor> = super.getAudioProcessors().let { it.drop(1).toTypedArray() + it[0] }
    override fun getAudioProcessors(): Array<AudioProcessor> = stages
}

/** 与单个 FFmpeg Renderer 同属播放线程；路由变化在完整输入缓冲写完后应用。 */
internal class DtsStereoAudioSink(
    delegate: AudioSink,
    private val processor: DtsStereoAudioProcessor,
    private val sourceFormatSupport: (Format) -> Int = delegate::getFormatSupport,
    private val isStereoOutput: (AudioAttributes, AudioDeviceInfo?) -> Boolean,
) : ForwardingAudioSink(delegate) {
    private data class Input(val format: Format, val bufferSize: Int, val channels: IntArray?, val isDts: Boolean)
    var nextSourceIsDts = false
    private var input: Input? = null
    private var pendingBuffer: ByteBuffer? = null
    private var routeDirty = false
    private var attributes = AudioAttributes.DEFAULT
    private var preferredDevice: AudioDeviceInfo? = null

    // 只允许末端下混输出 float，解码器的输出位深选择继续服从原 Sink，其他编码不变。
    override fun getFormatSupport(format: Format): Int = sourceFormatSupport(format)
    override fun supportsFormat(format: Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun configure(format: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        input = Input(format, specifiedBufferSize, outputChannels, nextSourceIsDts)
        processor.downmixEnabled = nextSourceIsDts && isStereoOutput(attributes, preferredDevice)
        routeDirty = false
        super.configure(format, specifiedBufferSize, outputChannels)
    }

    override fun setListener(listener: AudioSink.Listener) {
        super.setListener(object : AudioSink.Listener by listener {
            override fun onAudioCapabilitiesChanged() {
                routeDirty = true
                listener.onAudioCapabilitiesChanged()
            }
        })
    }
    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        attributes = audioAttributes
        routeDirty = true
        super.setAudioAttributes(audioAttributes)
    }
    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        preferredDevice = audioDeviceInfo
        routeDirty = true
        super.setPreferredDevice(audioDeviceInfo)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (pendingBuffer == null && routeDirty) {
            routeDirty = false
            input?.let { current ->
                val enabled = current.isDts && isStereoOutput(attributes, preferredDevice)
                if (enabled != processor.downmixEnabled) {
                    processor.downmixEnabled = enabled
                    try {
                        // DefaultAudioSink 排空旧处理链后才切换格式，不丢弃旧 PCM。
                        super.configure(current.format, current.bufferSize, current.channels)
                    } catch (e: AudioSink.ConfigurationException) {
                        throw AudioSink.InitializationException("DTS output route reconfiguration failed", 0, current.format, false, e)
                    }
                }
            }
        }
        val consumed = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        pendingBuffer = if (consumed) null else buffer
        return consumed
    }
    override fun flush() {
        pendingBuffer = null
        super.flush()
    }
    override fun reset() {
        input = null
        pendingBuffer = null
        routeDirty = false
        nextSourceIsDts = false
        super.reset()
    }
}

internal class DtsStereoAudioProcessor : BaseAudioProcessor() {
    var downmixEnabled = false
    // 系数按输入声道逐行排列；1.10.1 的默认工厂数组顺序会把中置的右声道映射丢掉。
    private val matrix = ChannelMixingMatrix(6, 2, floatArrayOf(
        1f, 0f, 0f, 1f, 0.7071f, 0.7071f, 0.5f, 0.5f, 0.7071f, 0f, 0f, 0.7071f,
    ))
    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (downmixEnabled && inputAudioFormat.channelCount == 6 && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT)
            AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_FLOAT) else AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        require(inputBuffer.remaining() % inputAudioFormat.bytesPerFrame == 0) { "DTS PCM frame is misaligned" }
        val frames = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        val output = replaceOutputBuffer(frames * outputAudioFormat.bytesPerFrame)
        // 浮点保留声道叠加的峰值余量，Android 在输出设备前应用系统音量；不加响度补偿。
        AudioMixingUtil.mix(inputBuffer, inputAudioFormat, output, outputAudioFormat, matrix, frames, false, false)
        output.flip()
    }
    override fun onReset() { downmixEnabled = false }
}
