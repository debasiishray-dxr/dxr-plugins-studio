package studio.dxr.pluginstudio.midi

import studio.dxr.pluginstudio.model.MidiNoteEvent
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

data class ImportedMidiSequence(
    val bpm: Int,
    val stepCount: Int,
    val notes: List<MidiNoteEvent>
)

/**
 * Standard MIDI File (SMF Format 0 & Format 1) binary reader and exporter.
 */
object MidiFileCodec {

    private const val TICKS_PER_QUARTER = 480
    private const val STEPS_PER_QUARTER = 4 // 16th note resolution

    fun exportMidi(
        outputStream: OutputStream,
        bpm: Int,
        notes: List<MidiNoteEvent>,
        trackName: String = "DXR Plugin Studio Track"
    ) {
        val ticksPerStep = TICKS_PER_QUARTER / STEPS_PER_QUARTER

        data class RawEvent(val tick: Int, val priority: Int, val bytes: ByteArray)

        val events = mutableListOf<RawEvent>()

        // Track name meta-event (0xFF 0x03) - clamp to 120 ASCII bytes so 1-byte VLQ never overflows
        val nameBytes = trackName.take(120).toByteArray(Charsets.US_ASCII)
        events.add(
            RawEvent(
                tick = 0,
                priority = 0,
                bytes = byteArrayOf(0xFF.toByte(), 0x03.toByte(), nameBytes.size.toByte()) + nameBytes
            )
        )

        // Tempo meta-event (0xFF 0x51 0x03 tt tt tt)
        val microPerQuarter = (60_000_000 / bpm.coerceIn(40, 240))
        events.add(
            RawEvent(
                tick = 0,
                priority = 1,
                bytes = byteArrayOf(
                    0xFF.toByte(), 0x51.toByte(), 0x03.toByte(),
                    ((microPerQuarter shr 16) and 0xFF).toByte(),
                    ((microPerQuarter shr 8) and 0xFF).toByte(),
                    (microPerQuarter and 0xFF).toByte()
                )
            )
        )

        for (note in notes) {
            val startTick = note.startStep.coerceAtLeast(0) * ticksPerStep
            val endTick = (note.startStep + note.durationSteps.coerceAtLeast(1)) * ticksPerStep
            val key = note.midiNote.coerceIn(0, 127).toByte()
            val vel = note.velocity.coerceIn(1, 127).toByte()
            events.add(RawEvent(startTick, 3, byteArrayOf(0x90.toByte(), key, vel)))
            events.add(RawEvent(endTick, 2, byteArrayOf(0x80.toByte(), key, 0x00.toByte())))
        }

        events.sortWith(compareBy<RawEvent> { it.tick }.thenBy { it.priority })

        val trackStream = ByteArrayOutputStream()
        var lastTick = 0
        for (ev in events) {
            val delta = (ev.tick - lastTick).coerceAtLeast(0)
            lastTick = ev.tick
            writeVlq(trackStream, delta)
            trackStream.write(ev.bytes)
        }
        // End of Track meta-event
        writeVlq(trackStream, 0)
        trackStream.write(byteArrayOf(0xFF.toByte(), 0x2F.toByte(), 0x00.toByte()))
        val trackBytes = trackStream.toByteArray()

        val out = DataOutputStream(outputStream)
        // MThd header
        out.writeBytes("MThd")
        out.writeInt(6)
        out.writeShort(0) // Format 0
        out.writeShort(1) // 1 track
        out.writeShort(TICKS_PER_QUARTER)
        // MTrk header
        out.writeBytes("MTrk")
        out.writeInt(trackBytes.size)
        out.write(trackBytes)
        out.flush()
    }

    fun importMidi(inputStream: InputStream): Result<ImportedMidiSequence> {
        return runCatching {
            val bytes = inputStream.readBytes()
            if (bytes.size < 14) error("File too small to be a valid MIDI file")
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)

            val headerTag = ByteArray(4).also { bb.get(it) }
            if (String(headerTag, Charsets.US_ASCII) != "MThd") {
                error("Invalid MIDI header signature (expected MThd)")
            }
            val headerLength = bb.int
            bb.short // format
            val numTracks = bb.short.toInt() and 0xFFFF
            val division = bb.short.toInt() and 0xFFFF
            if (headerLength > 6) {
                val targetPos = (bb.position().toLong() + (headerLength.toLong() - 6L))
                    .coerceIn(bb.position().toLong(), bytes.size.toLong()).toInt()
                bb.position(targetPos)
            }
            val ticksPerQuarter = if ((division and 0x8000) == 0) division.coerceAtLeast(1) else 480
            val ticksPerStep = ticksPerQuarter.toDouble() / STEPS_PER_QUARTER

            var detectedBpm = 120
            val parsedNotes = mutableListOf<MidiNoteEvent>()

            for (trackIndex in 0 until numTracks) {
                if (bb.remaining() < 8) break
                val chunkTag = ByteArray(4).also { bb.get(it) }
                val chunkLen = bb.int.coerceAtLeast(0)
                val trackEnd = (bb.position().toLong() + chunkLen.toLong())
                    .coerceAtMost(bytes.size.toLong()).toInt()
                if (String(chunkTag, Charsets.US_ASCII) != "MTrk") {
                    bb.position(trackEnd)
                    continue
                }

                var currentTick = 0
                var runningStatus = 0
                val activeNotes = mutableMapOf<Int, Pair<Int, Int>>() // note -> (startTick, velocity)

                while (bb.position() < trackEnd) {
                    val delta = readVlq(bb, trackEnd)
                    currentTick += delta
                    if (bb.position() >= trackEnd) break

                    val peek = bb.get(bb.position()).toInt() and 0xFF
                    val status = if (peek >= 0x80) {
                        bb.get()
                        if (peek < 0xF0) runningStatus = peek
                        peek
                    } else {
                        runningStatus
                    }

                    when {
                        status == 0xFF -> {
                            if (bb.position() >= trackEnd) break
                            val metaType = bb.get().toInt() and 0xFF
                            val len = readVlq(bb, trackEnd)
                            if (metaType == 0x51 && len == 3 && bb.position() + 3 <= trackEnd) {
                                val b0 = bb.get().toInt() and 0xFF
                                val b1 = bb.get().toInt() and 0xFF
                                val b2 = bb.get().toInt() and 0xFF
                                val micro = (b0 shl 16) or (b1 shl 8) or b2
                                if (micro > 0) {
                                    detectedBpm = (60_000_000 / micro).coerceIn(40, 240)
                                }
                            } else {
                                val nextPos = (bb.position().toLong() + len.toLong())
                                    .coerceAtMost(trackEnd.toLong()).toInt()
                                bb.position(nextPos)
                            }
                        }
                        status == 0xF0 || status == 0xF7 -> {
                            val len = readVlq(bb, trackEnd)
                            val nextPos = (bb.position().toLong() + len.toLong())
                                .coerceAtMost(trackEnd.toLong()).toInt()
                            bb.position(nextPos)
                        }
                        (status and 0xF0) == 0x90 -> {
                            if (bb.position() + 2 > trackEnd) break
                            val key = bb.get().toInt() and 0x7F
                            val vel = bb.get().toInt() and 0x7F
                            if (vel > 0) {
                                activeNotes[key] = currentTick to vel
                            } else {
                                activeNotes.remove(key)?.let { (startTick, startVel) ->
                                    addNoteEvent(parsedNotes, key, startTick, currentTick, startVel, ticksPerStep)
                                }
                            }
                        }
                        (status and 0xF0) == 0x80 -> {
                            if (bb.position() + 2 > trackEnd) break
                            val key = bb.get().toInt() and 0x7F
                            bb.get() // release velocity
                            activeNotes.remove(key)?.let { (startTick, startVel) ->
                                addNoteEvent(parsedNotes, key, startTick, currentTick, startVel, ticksPerStep)
                            }
                        }
                        (status and 0xF0) in setOf(0xA0, 0xB0, 0xE0) -> {
                            bb.position((bb.position() + 2).coerceAtMost(trackEnd))
                        }
                        (status and 0xF0) in setOf(0xC0, 0xD0) -> {
                            bb.position((bb.position() + 1).coerceAtMost(trackEnd))
                        }
                        else -> break
                    }
                }
                bb.position(trackEnd)
            }

            val trimmedNotes = parsedNotes.filter { it.startStep in 0..127 }.take(512)
            val maxEndStep = trimmedNotes.maxOfOrNull { it.startStep + it.durationSteps } ?: 16
            val stepCount = when {
                maxEndStep <= 16 -> 16
                maxEndStep <= 32 -> 32
                maxEndStep <= 64 -> 64
                else -> 128
            }

            ImportedMidiSequence(
                bpm = detectedBpm,
                stepCount = stepCount,
                notes = trimmedNotes.filter { it.startStep < stepCount }
            )
        }
    }

    private fun addNoteEvent(
        target: MutableList<MidiNoteEvent>,
        midiNote: Int,
        startTick: Int,
        endTick: Int,
        velocity: Int,
        ticksPerStep: Double
    ) {
        val startStep = (startTick / ticksPerStep).roundToInt().coerceAtLeast(0)
        val durSteps = max(1, ((endTick - startTick) / ticksPerStep).roundToInt()).coerceAtMost(16)
        target.add(
            MidiNoteEvent(
                id = UUID.randomUUID().toString(),
                midiNote = midiNote.coerceIn(24, 108),
                startStep = startStep,
                durationSteps = durSteps,
                velocity = velocity.coerceIn(1, 127)
            )
        )
    }

    private fun writeVlq(out: ByteArrayOutputStream, value: Int) {
        var v = value.coerceAtLeast(0)
        val buffer = IntArray(4)
        var count = 0
        buffer[count++] = v and 0x7F
        v = v ushr 7
        while (v > 0 && count < 4) {
            buffer[count++] = (v and 0x7F) or 0x80
            v = v ushr 7
        }
        for (i in count - 1 downTo 0) {
            out.write(buffer[i])
        }
    }

    private fun readVlq(bb: ByteBuffer, limit: Int): Int {
        var value = 0
        var count = 0
        while (bb.position() < limit && count < 4) {
            val b = bb.get().toInt() and 0xFF
            value = (value shl 7) or (b and 0x7F)
            count++
            if ((b and 0x80) == 0) break
        }
        return value
    }
}
