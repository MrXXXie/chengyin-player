package dev.localaudio.player.audio

/** Tries to open AAudio streams in EXCLUSIVE mode and records real readback values. */
internal object ExclusiveProbe {
    val SAMPLE_RATES = intArrayOf(44100, 48000, 96000, 192000)

    fun probe(
        deviceId: Int,
        sampleRates: IntArray = SAMPLE_RATES,
        formatCode: Int = 0,
        performanceModes: IntArray = intArrayOf(1, 0),
        generation: SystemOutputGate.Stamp? = UsbDirectStore.outputGate.ticket()
    ): List<ExclusiveAttempt> = UsbDirectStore.outputGate.probe(generation) {
        perform(deviceId, sampleRates, formatCode, performanceModes, generation)
    } ?: emptyList()

    private fun perform(deviceId: Int, sampleRates: IntArray, formatCode: Int, performanceModes: IntArray,
                        generation: SystemOutputGate.Stamp?): List<ExclusiveAttempt> {
        if (!OboeNative.available) {
            val list = ArrayList<ExclusiveAttempt>()
            for (perf in performanceModes) for (sr in sampleRates) {
                list.add(
                ExclusiveAttempt(
                    sampleRate = sr,
                    formatCode = formatCode,
                    requestedDeviceId = deviceId,
                    performanceMode = perf,
                    actualSharingMode = -1,
                    actualSampleRate = 0,
                    actualFormatCode = -1,
                    actualChannelCount = 0,
                    actualDeviceId = -1,
                    bufferSizeFrames = 0,
                    bufferCapacityFrames = 0,
                    errorCode = -1,
                    success = false,
                    timestampMs = System.currentTimeMillis()
                )
                )
            }
            return list
        }
        val result = ArrayList<ExclusiveAttempt>()
        val now = System.currentTimeMillis()
        for (perf in performanceModes) for (sr in sampleRates) {
            if (!UsbDirectStore.outputGate.admits(generation)) return result
            val handle = OboeNative.nativeOpen(
                sampleRate = sr,
                channelCount = 2,
                formatCode = formatCode,
                deviceId = deviceId,
                performanceMode = perf,
                sharingMode = 0,
                bufferFrames = 0
            )
            if (handle == 0L) {
                val err = OboeNative.nativeLastError()
                result.add(
                    ExclusiveAttempt(
                        sampleRate = sr,
                        formatCode = formatCode,
                        requestedDeviceId = deviceId,
                        performanceMode = perf,
                        actualSharingMode = -1,
                        actualSampleRate = 0,
                        actualFormatCode = -1,
                        actualChannelCount = 0,
                        actualDeviceId = -1,
                        bufferSizeFrames = 0,
                        bufferCapacityFrames = 0,
                        errorCode = err,
                        success = false,
                        timestampMs = now
                    )
                )
                continue
            }
            try {
                val sharing = OboeNative.nativeGetSharingMode(handle)
                val actualRate = OboeNative.nativeGetSampleRate(handle)
                val actualFormat = OboeNative.nativeGetFormat(handle)
                val actualChannels = OboeNative.nativeGetChannelCount(handle)
                val actualDevice = OboeNative.nativeGetDeviceId(handle)
                val bufSize = OboeNative.nativeGetBufferSizeInFrames(handle)
                val bufCap = OboeNative.nativeGetBufferCapacityInFrames(handle)
                val ok = exactExclusive(sr, 2, formatCode, deviceId, actualRate, actualChannels, actualFormat, actualDevice, sharing)
                result.add(
                    ExclusiveAttempt(
                        sampleRate = sr,
                        formatCode = formatCode,
                        requestedDeviceId = deviceId,
                        performanceMode = perf,
                        actualSharingMode = sharing,
                        actualSampleRate = actualRate,
                        actualFormatCode = actualFormat,
                        actualChannelCount = actualChannels,
                        actualDeviceId = actualDevice,
                        bufferSizeFrames = bufSize,
                        bufferCapacityFrames = bufCap,
                        errorCode = 0,
                        success = ok,
                        timestampMs = now
                    )
                )
            } finally {
                OboeNative.nativeClose(handle)
            }
        }
        return result
    }
}
