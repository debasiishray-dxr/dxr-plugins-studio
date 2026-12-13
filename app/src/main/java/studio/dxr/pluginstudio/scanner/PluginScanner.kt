package studio.dxr.pluginstudio.scanner

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import studio.dxr.pluginstudio.audio.WavDecoder
import studio.dxr.pluginstudio.audio.WavMetadata
import studio.dxr.pluginstudio.audio.decoder.DxrAudioSupportTier
import studio.dxr.pluginstudio.audio.decoder.DxrSharedAudioDecoder
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import studio.dxr.pluginstudio.autotune.decoder.DxrDecodedAudioInfo
import studio.dxr.pluginstudio.model.CompatibilityStatus
import studio.dxr.pluginstudio.model.PluginFormat
import studio.dxr.pluginstudio.model.PluginScanResult
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Static read-only file-import & compatibility scanner using Android Storage Access Framework
 * and DXR's shared audio format classification policy ([DxrSharedAudioDecoder]).
 *
 * Strictly enforces compatibility tiers:
 * - **SUPPORTED**: Verified `.wav`, `.mp3`, and `.flac` files decoded by DXR's shared streaming decoder.
 * - **RECOGNIZED**: `.sf2`, `.sfz`, `.ogg`, `.m4a`/`.mp4`/`.aac`, `.aiff`, `.wma`, `.webm`, `.mid`
 *   (header recognized and cataloged; playback engine NOT integrated — never reported as SUPPORTED).
 * - **UNSUPPORTED**: Encrypted/DRM files, corrupt/truncated audio, compressed WAV codecs, `.dll`, desktop `.vst3`, Mach-O.
 * - **NOT_TESTED**: ARM ELF `.so` libraries (never loaded or executed) and unrecognized file extensions.
 *
 * SECURITY GUARANTEE: Never executes, loads, or invokes imported files or native libraries.
 */
object PluginScanner {

    private val AUDIO_PROBE_EXTENSIONS = setOf(".wav", ".wave", ".mp3", ".flac")

    fun scanUri(
        context: Context,
        uri: Uri,
        hasPersistablePermission: Boolean
    ): Result<PluginScanResult> {
        return runCatching {
            val (displayName, sizeBytes) = queryFileMeta(context, uri)
            val headerBytes = ByteArray(4096)
            val bytesRead = context.contentResolver.openInputStream(uri)?.use { stream ->
                readUpTo(stream, headerBytes)
            } ?: error("Cannot open selected file via Storage Access Framework")
            val headerSlice = headerBytes.copyOf(bytesRead)

            val ext = extractExtension(displayName)
            val headerClass = DxrSharedAudioDecoder.classifyHeader(headerSlice)
            val shouldInspectAudio = ext in AUDIO_PROBE_EXTENSIONS ||
                headerClass.tier == DxrAudioSupportTier.SUPPORTED

            val decodedInfo = if (shouldInspectAudio) {
                DxrSharedAudioDecoder.inspectUri(context, uri.toString()).getOrNull()
            } else {
                null
            }
            val wavMeta = if (ext == ".wav" || decodedInfo?.format == DxrAudioFormat.WAV) {
                context.contentResolver.openInputStream(uri)?.use { WavDecoder.parseMetadata(it) }
            } else {
                null
            }

            analyzeBytes(
                displayName = displayName,
                uriString = uri.toString(),
                sizeBytes = sizeBytes,
                header = headerSlice,
                wavMeta = wavMeta,
                hasPersistablePermission = hasPersistablePermission,
                decodedInfo = decodedInfo
            )
        }
    }

    /**
     * Inspects a SAF directory tree (such as a desktop .vst3 bundle folder) in read-only mode
     * without loading or executing any binary inside it.
     */
    fun scanDirectoryTreeUri(
        context: Context,
        treeUri: Uri,
        hasPersistablePermission: Boolean
    ): Result<PluginScanResult> {
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val folderDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val (folderName, _) = queryFileMeta(context, folderDocUri)
            val cleanName = folderName.ifBlank { docId.substringAfterLast('/').substringAfterLast(':') }
            val ext = extractExtension(cleanName)

            val childNames = mutableListOf<String>()
            var estimatedSize = 0L
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            context.contentResolver.query(
                childrenUri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) {
                        cursor.getString(nameIdx)?.let { childNames.add(it) }
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        estimatedSize += cursor.getLong(sizeIdx).coerceAtLeast(0L)
                    }
                }
            }

            val isVst3Bundle = ext == ".vst3" || childNames.any { it.equals("Contents", ignoreCase = true) }
            if (isVst3Bundle) {
                val hintSummary = if (childNames.isNotEmpty()) {
                    "Bundle entries: ${childNames.take(4).joinToString(", ")}"
                } else {
                    "Directory bundle structure inspected"
                }
                PluginScanResult(
                    name = cleanName,
                    uriString = treeUri.toString(),
                    fileExtension = if (ext.isNotEmpty()) ext else ".vst3",
                    format = PluginFormat.VST3,
                    fileSizeBytes = if (estimatedSize > 0L) estimatedSize else -1L,
                    architecture = "Desktop VST3 Directory Bundle",
                    status = CompatibilityStatus.UNSUPPORTED,
                    scanNotes = "VST3 bundle directory inspected ($hintSummary). Desktop Windows/macOS VST3 bundles cannot be hosted on Android. Metadata cataloged only — never executed.",
                    headerSignatureHex = "DIR/VST3",
                    hasPersistablePermission = hasPersistablePermission
                )
            } else {
                PluginScanResult(
                    name = cleanName,
                    uriString = treeUri.toString(),
                    fileExtension = ext.ifEmpty { "dir" },
                    format = PluginFormat.OTHER,
                    fileSizeBytes = if (estimatedSize > 0L) estimatedSize else -1L,
                    architecture = "Folder (${childNames.size} entries)",
                    status = CompatibilityStatus.NOT_TESTED,
                    scanNotes = "Selected directory is not a recognized VST3 bundle. Use Import Files to select .wav, .mp3, .flac, .sf2, .sfz, .dll, .vst3, or .so files directly.",
                    headerSignatureHex = "DIR",
                    hasPersistablePermission = hasPersistablePermission
                )
            }
        }
    }

    fun scanLocalFile(file: File): Result<PluginScanResult> {
        return runCatching {
            val headerBytes = ByteArray(4096)
            val bytesRead = FileInputStream(file).use { readUpTo(it, headerBytes) }
            val headerSlice = headerBytes.copyOf(bytesRead)

            val ext = extractExtension(file.name)
            val headerClass = DxrSharedAudioDecoder.classifyHeader(headerSlice)
            val shouldInspectAudio = ext in AUDIO_PROBE_EXTENSIONS ||
                headerClass.tier == DxrAudioSupportTier.SUPPORTED

            val decodedInfo = if (shouldInspectAudio) {
                DxrSharedAudioDecoder.inspectFile(file).getOrNull()
            } else {
                null
            }
            val wavMeta = if (ext == ".wav" || decodedInfo?.format == DxrAudioFormat.WAV) {
                FileInputStream(file).use { WavDecoder.parseMetadata(it) }
            } else {
                null
            }

            val uriStr = runCatching { Uri.fromFile(file).toString() }
                .getOrElse { "file://${file.absolutePath}" }

            analyzeBytes(
                displayName = file.name,
                uriString = uriStr,
                sizeBytes = file.length(),
                header = headerSlice,
                wavMeta = wavMeta,
                hasPersistablePermission = true,
                decodedInfo = decodedInfo
            )
        }
    }

    internal fun analyzeBytes(
        displayName: String,
        uriString: String,
        sizeBytes: Long,
        header: ByteArray,
        wavMeta: WavMetadata?,
        hasPersistablePermission: Boolean,
        decodedInfo: DxrDecodedAudioInfo? = null
    ): PluginScanResult {
        val ext = extractExtension(displayName)
        val hexSig = header.take(8).joinToString(" ") { String.format("%02X", it) }

        val isRiff = header.size >= 12 && String(header, 0, 4, Charsets.US_ASCII) == "RIFF"
        val riffType = if (isRiff) String(header, 8, 4, Charsets.US_ASCII) else ""
        val isPeMz = header.size >= 2 && header[0] == 0x4D.toByte() && header[1] == 0x5A.toByte()
        val isElf = header.size >= 4 &&
            header[0] == 0x7F.toByte() && header[1] == 0x45.toByte() &&
            header[2] == 0x4C.toByte() && header[3] == 0x46.toByte()
        val isMachO = header.size >= 4 && (
            (header[0] == 0xCF.toByte() && header[1] == 0xFA.toByte() && header[2] == 0xED.toByte() && header[3] == 0xFE.toByte()) ||
                (header[0] == 0xFE.toByte() && header[1] == 0xED.toByte() && header[2] == 0xFA.toByte() && header[3] == 0xCF.toByte()) ||
                (header[0] == 0xCA.toByte() && header[1] == 0xFE.toByte() && header[2] == 0xBA.toByte() && header[3] == 0xBE.toByte())
            )

        // Check decoded audio info first if the shared DXR decoder successfully verified MP3 or FLAC
        if (decodedInfo != null &&
            (decodedInfo.format == DxrAudioFormat.MP3 || decodedInfo.format == DxrAudioFormat.FLAC)
        ) {
            return buildSupportedCompressedAudioResult(
                displayName = displayName,
                uriString = uriString,
                ext = ext.ifEmpty { ".${decodedInfo.format.extension}" },
                sizeBytes = sizeBytes,
                hexSig = hexSig,
                hasPersistablePermission = hasPersistablePermission,
                info = decodedInfo
            )
        }

        val headerClass = DxrSharedAudioDecoder.classifyHeader(header)

        return when {
            ext == ".wav" || ext == ".wave" || (isRiff && riffType == "WAVE") -> {
                if (isRiff && riffType == "WAVE" && wavMeta != null) {
                    val chLabel = channelLabel(wavMeta.channels)
                    val isSupportedWav = ((wavMeta.audioFormat == 1 && wavMeta.bitDepth in setOf(8, 16, 24, 32)) ||
                        (wavMeta.audioFormat == 3 && wavMeta.bitDepth == 32)) &&
                        (wavMeta.channels == 1 || wavMeta.channels == 2) &&
                        wavMeta.sampleRate in 8000..192000 &&
                        wavMeta.dataSizeBytes > 0

                    when {
                        isSupportedWav -> {
                            val encLabel = if (wavMeta.audioFormat == 3) "32-bit Float" else "${wavMeta.bitDepth}-bit PCM"
                            PluginScanResult(
                                name = displayName,
                                uriString = uriString,
                                fileExtension = ext.ifEmpty { ".wav" },
                                format = PluginFormat.WAV,
                                fileSizeBytes = sizeBytes,
                                architecture = "WAV (${wavMeta.sampleRate} Hz · $encLabel · $chLabel)",
                                status = CompatibilityStatus.SUPPORTED,
                                scanNotes = "Verified $encLabel WAV supported by DXR's shared streaming decoder (Arrangement, Sampler, Unified Mixer, AutoTune & AudioTrack playback).",
                                headerSignatureHex = hexSig,
                                hasPersistablePermission = hasPersistablePermission,
                                sampleRate = wavMeta.sampleRate,
                                channels = wavMeta.channels,
                                bitDepth = wavMeta.bitDepth,
                                durationMs = wavMeta.durationMs
                            )
                        }
                        wavMeta.audioFormat == 1 || wavMeta.audioFormat == 3 -> PluginScanResult(
                            name = displayName,
                            uriString = uriString,
                            fileExtension = ext.ifEmpty { ".wav" },
                            format = PluginFormat.WAV,
                            fileSizeBytes = sizeBytes,
                            architecture = "WAV (${wavMeta.sampleRate} Hz · ${wavMeta.bitDepth}-bit · $chLabel)",
                            status = CompatibilityStatus.RECOGNIZED,
                            scanNotes = "Valid WAV header recognized (${wavMeta.sampleRate} Hz, ${wavMeta.bitDepth}-bit, $chLabel), but outside DXR's supported mono/stereo 8–192 kHz playback profile.",
                            headerSignatureHex = hexSig,
                            hasPersistablePermission = hasPersistablePermission,
                            sampleRate = wavMeta.sampleRate,
                            channels = wavMeta.channels,
                            bitDepth = wavMeta.bitDepth,
                            durationMs = wavMeta.durationMs
                        )
                        else -> PluginScanResult(
                            name = displayName,
                            uriString = uriString,
                            fileExtension = ext.ifEmpty { ".wav" },
                            format = PluginFormat.WAV,
                            fileSizeBytes = sizeBytes,
                            architecture = "Compressed WAV (Codec #${wavMeta.audioFormat})",
                            status = CompatibilityStatus.UNSUPPORTED,
                            scanNotes = "WAV container uses non-PCM compression (format tag ${wavMeta.audioFormat}). Standard PCM/Float WAV, MP3, or FLAC is required.",
                            headerSignatureHex = hexSig,
                            hasPersistablePermission = hasPersistablePermission
                        )
                    }
                } else {
                    PluginScanResult(
                        name = displayName,
                        uriString = uriString,
                        fileExtension = ext.ifEmpty { ".wav" },
                        format = PluginFormat.WAV,
                        fileSizeBytes = sizeBytes,
                        architecture = "Invalid or Corrupted WAV Header",
                        status = CompatibilityStatus.UNSUPPORTED,
                        scanNotes = "File uses .wav extension, but a valid RIFF/WAVE header could not be parsed. File was not executed.",
                        headerSignatureHex = hexSig,
                        hasPersistablePermission = hasPersistablePermission
                    )
                }
            }

            ext == ".mp3" || headerClass.supportedFormat == DxrAudioFormat.MP3 -> {
                if (headerClass.supportedFormat == DxrAudioFormat.MP3) {
                    PluginScanResult(
                        name = displayName,
                        uriString = uriString,
                        fileExtension = ext.ifEmpty { ".mp3" },
                        format = PluginFormat.MP3,
                        fileSizeBytes = sizeBytes,
                        architecture = "MP3 (MPEG Layer III Audio)",
                        status = CompatibilityStatus.SUPPORTED,
                        scanNotes = "Verified MP3 stream supported by DXR's shared streaming decoder (Arrangement, Sampler, Unified Mixer, AutoTune & AudioTrack playback).",
                        headerSignatureHex = hexSig,
                        hasPersistablePermission = hasPersistablePermission
                    )
                } else {
                    PluginScanResult(
                        name = displayName,
                        uriString = uriString,
                        fileExtension = ext.ifEmpty { ".mp3" },
                        format = PluginFormat.MP3,
                        fileSizeBytes = sizeBytes,
                        architecture = "Invalid or Corrupted MP3 Stream",
                        status = CompatibilityStatus.UNSUPPORTED,
                        scanNotes = headerClass.reason,
                        headerSignatureHex = hexSig,
                        hasPersistablePermission = hasPersistablePermission
                    )
                }
            }

            ext == ".flac" || headerClass.supportedFormat == DxrAudioFormat.FLAC -> {
                if (headerClass.supportedFormat == DxrAudioFormat.FLAC) {
                    PluginScanResult(
                        name = displayName,
                        uriString = uriString,
                        fileExtension = ext.ifEmpty { ".flac" },
                        format = PluginFormat.FLAC,
                        fileSizeBytes = sizeBytes,
                        architecture = "FLAC (Lossless Audio)",
                        status = CompatibilityStatus.SUPPORTED,
                        scanNotes = "Verified FLAC lossless stream supported by DXR's shared streaming decoder (Arrangement, Sampler, Unified Mixer, AutoTune & AudioTrack playback).",
                        headerSignatureHex = hexSig,
                        hasPersistablePermission = hasPersistablePermission
                    )
                } else {
                    PluginScanResult(
                        name = displayName,
                        uriString = uriString,
                        fileExtension = ext.ifEmpty { ".flac" },
                        format = PluginFormat.FLAC,
                        fileSizeBytes = sizeBytes,
                        architecture = "Invalid or Corrupted FLAC Stream",
                        status = CompatibilityStatus.UNSUPPORTED,
                        scanNotes = headerClass.reason,
                        headerSignatureHex = hexSig,
                        hasPersistablePermission = hasPersistablePermission
                    )
                }
            }

            ext == ".sf2" -> {
                val validSfbk = isRiff && riffType == "sfbk"
                PluginScanResult(
                    name = displayName,
                    uriString = uriString,
                    fileExtension = ext,
                    format = PluginFormat.SF2,
                    fileSizeBytes = sizeBytes,
                    architecture = if (validSfbk) "SoundFont 2 Bank (RIFF/sfbk)" else "Unverified SF2 File",
                    status = if (validSfbk) CompatibilityStatus.RECOGNIZED else CompatibilityStatus.NOT_TESTED,
                    scanNotes = if (validSfbk) {
                        "SoundFont 2 bank recognized (valid RIFF/sfbk header). Cataloged in library only — playback is unavailable until a compatible SoundFont engine is integrated."
                    } else {
                        "File uses .sf2 extension, but standard RIFF/sfbk signature was not detected. Cataloged safely without execution."
                    },
                    headerSignatureHex = hexSig,
                    hasPersistablePermission = hasPersistablePermission
                )
            }

            ext == ".sfz" -> {
                val sampleText = String(header, Charsets.UTF_8)
                val hasSfzOpcodes = sampleText.contains("<region>", ignoreCase = true) ||
                    sampleText.contains("<group>", ignoreCase = true) ||
                    sampleText.contains("<control>", ignoreCase = true) ||
                    sampleText.contains("<global>", ignoreCase = true) ||
                    sampleText.contains("sample=", ignoreCase = true)
                PluginScanResult(
                    name = displayName,
                    uriString = uriString,
                    fileExtension = ext,
                    format = PluginFormat.SFZ,
                    fileSizeBytes = sizeBytes,
                    architecture = "SFZ Text Instrument Definition",
                    status = if (hasSfzOpcodes) CompatibilityStatus.RECOGNIZED else CompatibilityStatus.NOT_TESTED,
                    scanNotes = if (hasSfzOpcodes) {
                        "SFZ opcode definition recognized. Indexed in library only — playback is unavailable until a compatible SFZ instrument engine is integrated."
                    } else {
                        "File uses .sfz extension without recognizable SFZ opcodes in the opening header. Not executed."
                    },
                    headerSignatureHex = hexSig,
                    hasPersistablePermission = hasPersistablePermission
                )
            }

            headerClass.tier == DxrAudioSupportTier.RECOGNIZED ||
                ext in setOf(".ogg", ".opus", ".m4a", ".mp4", ".aac", ".aif", ".aiff", ".wma", ".webm", ".mid", ".midi") -> {
                val mappedFormat = when {
                    headerClass.formatCode == "OGG" || ext in setOf(".ogg", ".opus") -> PluginFormat.OGG
                    headerClass.formatCode == "M4A" || ext in setOf(".m4a", ".mp4", ".aac") -> PluginFormat.M4A
                    headerClass.formatCode == "AIFF" || ext in setOf(".aif", ".aiff") -> PluginFormat.AIFF
                    headerClass.formatCode == "WMA" || ext == ".wma" -> PluginFormat.WMA
                    headerClass.formatCode == "MID" || ext in setOf(".mid", ".midi") -> PluginFormat.MIDI
                    else -> PluginFormat.OTHER
                }
                val isVerifiedHeader = headerClass.tier == DxrAudioSupportTier.RECOGNIZED
                PluginScanResult(
                    name = displayName,
                    uriString = uriString,
                    fileExtension = ext.ifEmpty { ".${mappedFormat.badge.lowercase()}" },
                    format = mappedFormat,
                    fileSizeBytes = sizeBytes,
                    architecture = if (isVerifiedHeader) headerClass.formatLabel else "${mappedFormat.displayName} (Unverified Header)",
                    status = if (isVerifiedHeader) CompatibilityStatus.RECOGNIZED else CompatibilityStatus.UNSUPPORTED,
                    scanNotes = if (isVerifiedHeader) {
                        headerClass.reason
                    } else {
                        "File uses $ext extension, but a valid ${mappedFormat.displayName} header was not detected. Supported playback formats: WAV, MP3, and FLAC."
                    },
                    headerSignatureHex = hexSig,
                    hasPersistablePermission = hasPersistablePermission
                )
            }

            headerClass.formatCode == "DRM" -> {
                PluginScanResult(
                    name = displayName,
                    uriString = uriString,
                    fileExtension = ext.ifEmpty { "(drm)" },
                    format = PluginFormat.OTHER,
                    fileSizeBytes = sizeBytes,
                    architecture = "Encrypted / DRM Protected Audio",
                    status = CompatibilityStatus.UNSUPPORTED,
                    scanNotes = headerClass.reason,
                    headerSignatureHex = hexSig,
                    hasPersistablePermission = hasPersistablePermission
                )
            }

            ext == ".dll" || (isPeMz && ext != ".vst3") -> {
                val arch = detectPeArchitecture(header)
                PluginScanResult(
                    name = displayName,
                    uriString = uriString,
                    fileExtension = ext.ifEmpty { ".dll" },
                    format = PluginFormat.DLL,
                    fileSizeBytes = sizeBytes,
                    architecture = arch,
                    status = CompatibilityStatus.UNSUPPORTED,
                    scanNotes = "Windows plugin binary detected ($arch). Windows DLL / VST2 binaries are not executable on Android. Inspected via static header bytes only — never executed.",
                    headerSignatureHex = hexSig,
                    hasPersistablePermission = hasPersistablePermission
                )
            }

            ext == ".vst3" -> {
                val (arch, status, note) = when {
                    isPeMz -> {
                        val peArch = detectPeArchitecture(header)
                        Triple(
                            "Windows VST3 ($peArch)",
                            CompatibilityStatus.UNSUPPORTED,
                            "Windows VST3 binary detected ($peArch). Windows VST3 plugins are not compatible with Android. Inspected statically — never executed."
                        )
                    }
                    isMachO -> Triple(
                        "macOS VST3 (Mach-O)",
                        CompatibilityStatus.UNSUPPORTED,
                        "macOS Mach-O VST3 binary detected. macOS desktop plugins cannot run on Android. Inspected statically — never executed."
                    )
                    isElf -> {
                        val elfInfo = detectElfArchitecture(header)
                        if (elfInfo.isArmAndroidCompatible) {
                            Triple(
                                "ELF VST3 (${elfInfo.label})",
                                CompatibilityStatus.NOT_TESTED,
                                "ARM ELF VST3 binary detected (${elfInfo.label}). DXR Plugin Studio does not load or execute external native VST3 binaries automatically."
                            )
                        } else {
                            Triple(
                                "Desktop ELF VST3 (${elfInfo.label})",
                                CompatibilityStatus.UNSUPPORTED,
                                "Desktop Linux ELF VST3 binary (${elfInfo.label}) is incompatible with ARM Android devices. Never executed."
                            )
                        }
                    }
                    else -> Triple(
                        "VST3 File / Container",
                        CompatibilityStatus.UNSUPPORTED,
                        "VST3 file detected. Desktop VST3 hosting is not supported on Android. Cataloged for inventory only — never executed."
                    )
                }
                PluginScanResult(
                    name = displayName,
                    uriString = uriString,
                    fileExtension = ext,
                    format = PluginFormat.VST3,
                    fileSizeBytes = sizeBytes,
                    architecture = arch,
                    status = status,
                    scanNotes = note,
                    headerSignatureHex = hexSig,
                    hasPersistablePermission = hasPersistablePermission
                )
            }

            ext == ".so" || isElf -> {
                if (isElf) {
                    val elfInfo = detectElfArchitecture(header)
                    val status = if (elfInfo.isArmAndroidCompatible) {
                        CompatibilityStatus.NOT_TESTED
                    } else {
                        CompatibilityStatus.UNSUPPORTED
                    }
                    val note = if (elfInfo.isArmAndroidCompatible) {
                        "Native shared library (.so — ${elfInfo.label}) identified. Arbitrary untrusted native libraries are never loaded or executed for security."
                    } else {
                        "Native shared library (.so — ${elfInfo.label}) targets a non-ARM architecture and untrusted native libraries are never loaded or executed."
                    }
                    PluginScanResult(
                        name = displayName,
                        uriString = uriString,
                        fileExtension = ext.ifEmpty { ".so" },
                        format = PluginFormat.SO,
                        fileSizeBytes = sizeBytes,
                        architecture = "ELF Shared Library (${elfInfo.label})",
                        status = status,
                        scanNotes = note,
                        headerSignatureHex = hexSig,
                        hasPersistablePermission = hasPersistablePermission
                    )
                } else {
                    PluginScanResult(
                        name = displayName,
                        uriString = uriString,
                        fileExtension = ext,
                        format = PluginFormat.SO,
                        fileSizeBytes = sizeBytes,
                        architecture = "Non-ELF .so File",
                        status = CompatibilityStatus.UNSUPPORTED,
                        scanNotes = "File uses .so extension without a valid ELF shared library header. Never loaded or executed.",
                        headerSignatureHex = hexSig,
                        hasPersistablePermission = hasPersistablePermission
                    )
                }
            }

            else -> {
                val isDesktopBinary = isPeMz || isMachO ||
                    ext in setOf(".component", ".aax", ".clap", ".exe", ".dylib", ".vst")
                val arch = when {
                    isPeMz -> detectPeArchitecture(header)
                    isMachO -> "macOS Mach-O Binary"
                    else -> if (ext.isNotEmpty()) "Unrecognized ($ext)" else "Unknown Format"
                }
                val status = if (isDesktopBinary) CompatibilityStatus.UNSUPPORTED else CompatibilityStatus.NOT_TESTED
                PluginScanResult(
                    name = displayName,
                    uriString = uriString,
                    fileExtension = ext.ifEmpty { "(none)" },
                    format = PluginFormat.OTHER,
                    fileSizeBytes = sizeBytes,
                    architecture = arch,
                    status = status,
                    scanNotes = if (isDesktopBinary) {
                        "Desktop binary or plugin format ($ext) cannot run natively on Android. Inspected statically only — never executed."
                    } else {
                        "Extension \"$ext\" has not been tested in DXR Plugin Studio. Import .wav, .mp3, or .flac files for active audio playback. Never executed."
                    },
                    headerSignatureHex = hexSig,
                    hasPersistablePermission = hasPersistablePermission
                )
            }
        }
    }

    private fun buildSupportedCompressedAudioResult(
        displayName: String,
        uriString: String,
        ext: String,
        sizeBytes: Long,
        hexSig: String,
        hasPersistablePermission: Boolean,
        info: DxrDecodedAudioInfo
    ): PluginScanResult {
        val pluginFormat = when (info.format) {
            DxrAudioFormat.MP3 -> PluginFormat.MP3
            DxrAudioFormat.FLAC -> PluginFormat.FLAC
            else -> PluginFormat.WAV
        }
        val chLabel = channelLabel(info.channels)
        val validProfile = info.channels in 1..2 && info.sampleRate in 8_000..192_000 && info.totalFrames > 0L
        return if (validProfile) {
            PluginScanResult(
                name = displayName,
                uriString = uriString,
                fileExtension = ext,
                format = pluginFormat,
                fileSizeBytes = sizeBytes,
                architecture = "${info.encodingLabel} (${info.sampleRate} Hz · $chLabel)",
                status = CompatibilityStatus.SUPPORTED,
                scanNotes = "Verified ${info.format.displayLabel} stream (${info.sampleRate} Hz, $chLabel, ${info.bitDepth}-bit) supported by DXR's shared streaming decoder across Arrangement, Sampler, Unified Mixer, AutoTune & AudioTrack playback.",
                headerSignatureHex = hexSig,
                hasPersistablePermission = hasPersistablePermission,
                sampleRate = info.sampleRate,
                channels = info.channels,
                bitDepth = info.bitDepth,
                durationMs = info.durationMs
            )
        } else {
            PluginScanResult(
                name = displayName,
                uriString = uriString,
                fileExtension = ext,
                format = pluginFormat,
                fileSizeBytes = sizeBytes,
                architecture = "${info.encodingLabel} (${info.sampleRate} Hz · $chLabel)",
                status = CompatibilityStatus.UNSUPPORTED,
                scanNotes = "${info.format.displayLabel} stream is empty or outside supported mono/stereo 8–192 kHz profile.",
                headerSignatureHex = hexSig,
                hasPersistablePermission = hasPersistablePermission,
                sampleRate = info.sampleRate,
                channels = info.channels,
                bitDepth = info.bitDepth,
                durationMs = info.durationMs
            )
        }
    }

    private fun channelLabel(channels: Int): String = when (channels) {
        1 -> "Mono"
        2 -> "Stereo"
        else -> "${channels}ch"
    }

    private data class ElfInfo(val label: String, val isArmAndroidCompatible: Boolean)

    private fun detectPeArchitecture(header: ByteArray): String {
        if (header.size < 64) return "Windows PE/COFF"
        val peOffset = ByteBuffer.wrap(header, 0x3C, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (peOffset < 0 || peOffset > header.size - 6) return "Windows PE Binary"
        if (header[peOffset] != 'P'.code.toByte() || header[peOffset + 1] != 'E'.code.toByte()) {
            return "Windows MZ Binary"
        }
        val machine = ByteBuffer.wrap(header, peOffset + 4, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        return when (machine) {
            0x8664 -> "Windows x86_64 (64-bit)"
            0x014C -> "Windows x86 (32-bit)"
            0xAA64 -> "Windows ARM64"
            else -> "Windows PE (0x${machine.toString(16).uppercase()})"
        }
    }

    private fun detectElfArchitecture(header: ByteArray): ElfInfo {
        if (header.size < 20) return ElfInfo("ELF Binary", false)
        val elfClass = header[4].toInt() and 0xFF
        val bits = if (elfClass == 2) "64-bit" else if (elfClass == 1) "32-bit" else ""
        val machine = ByteBuffer.wrap(header, 18, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        return when (machine) {
            0xB7 -> ElfInfo("ARM64 aarch64", true)
            0x28 -> ElfInfo("ARM32 armeabi-v7a", true)
            0x3E -> ElfInfo("x86_64 $bits".trim(), false)
            0x03 -> ElfInfo("x86 $bits".trim(), false)
            else -> ElfInfo("ELF 0x${machine.toString(16).uppercase()}", false)
        }
    }

    private fun extractExtension(fileName: String): String {
        val trimmed = fileName.trim()
        val dotIdx = trimmed.lastIndexOf('.')
        if (dotIdx <= 0 || dotIdx == trimmed.lastIndex) return ""
        return trimmed.substring(dotIdx).lowercase()
    }

    private fun queryFileMeta(context: Context, uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "Imported_File"
        var size = -1L
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        } catch (_: Exception) {
        }
        return name to size
    }

    private fun readUpTo(stream: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val read = stream.read(buf, total, buf.size - total)
            if (read <= 0) break
            total += read
        }
        return total
    }
}
