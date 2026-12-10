package studio.dxr.pluginstudio.midi

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import studio.dxr.pluginstudio.model.MidiNoteEvent
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.model.MidiQuantization
import studio.dxr.pluginstudio.model.VelocityMode
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

data class MidiWorkspaceState(
    val currentProjectId: Long? = null,
    val projectName: String = "Midnight Arp Sketch",
    val bpm: Int = 118,
    val stepCount: Int = 16,
    val quantization: MidiQuantization = MidiQuantization.SIXTEENTH,
    val velocityMode: VelocityMode = VelocityMode.TOUCH_POSITION,
    val fixedVelocity: Int = 104,
    val keyboardOctaveCount: Int = 2, // 2..5 octaves
    val rollBaseOctave: Int = 4,
    val notes: List<MidiNoteEvent> = emptyList(),
    val selectedNoteId: String? = null,
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val isLooping: Boolean = true,
    val isRecording: Boolean = false,
    val metronomeEnabled: Boolean = false,
    val currentStep: Int = -1,
    val stepRecordCursor: Int = 0,
    val lastEventSummary: String = "Ready for MIDI input"
)

/**
 * Dedicated MIDI event processing, quantization, recording, and sequencing engine.
 * Kept strictly separate from Jetpack Compose UI rendering.
 */
class MidiWorkspaceEngine(
    private val scope: CoroutineScope,
    private val onAudioNoteOn: (midiNote: Int, velocity: Int) -> Unit,
    private val onAudioNoteOff: (midiNote: Int) -> Unit,
    private val onAudioAllNotesOff: () -> Unit,
    private val onMetronomeTick: (accent: Boolean) -> Unit
) {
    private val _state = MutableStateFlow(MidiWorkspaceState())
    val state: StateFlow<MidiWorkspaceState> = _state.asStateFlow()

    private val _activeNotes = MutableStateFlow<Set<Int>>(emptySet())
    val activeNotes: StateFlow<Set<Int>> = _activeNotes.asStateFlow()

    private var sequencerJob: Job? = null
    @Volatile private var pausedStep: Int = -1

    private data class RecordingNoteTracker(
        val noteId: String,
        val startStep: Int,
        val startTimeMs: Long
    )

    private val recordingHeldNotes = mutableMapOf<Int, RecordingNoteTracker>()

    fun processNoteOn(
        midiNote: Int,
        velocity: Int,
        source: String = "Keyboard",
        allowRecording: Boolean = true
    ) {
        val clampedNote = midiNote.coerceIn(0, 127)
        val clampedVel = velocity.coerceIn(1, 127)

        onAudioNoteOn(clampedNote, clampedVel)
        _activeNotes.update { it + clampedNote }

        val current = _state.value
        val summary = "$source · ON ${MidiNoteUtils.noteName(clampedNote)} (vel $clampedVel)"
        _state.update { it.copy(lastEventSummary = summary) }

        if (allowRecording && current.isRecording) {
            val q = current.quantization.stepDivision
            val rawStep = if (current.isPlaying && current.currentStep >= 0) {
                current.currentStep
            } else {
                current.stepRecordCursor
            }
            val snappedStart = quantizeStep(rawStep, q, current.stepCount)
            val initialDuration = q.coerceAtMost(current.stepCount - snappedStart).coerceAtLeast(1)
            val newId = UUID.randomUUID().toString()
            val newEvent = MidiNoteEvent(
                id = newId,
                midiNote = clampedNote,
                startStep = snappedStart,
                durationSteps = initialDuration,
                velocity = clampedVel
            )

            _state.update { st ->
                val withoutDuplicate = st.notes.filterNot {
                    it.midiNote == clampedNote && it.startStep == snappedStart
                }
                val nextCursor = if (!st.isPlaying) {
                    (snappedStart + q) % st.stepCount
                } else {
                    st.stepRecordCursor
                }
                st.copy(
                    notes = withoutDuplicate + newEvent,
                    selectedNoteId = newId,
                    stepRecordCursor = nextCursor
                )
            }

            if (current.isPlaying) {
                synchronized(recordingHeldNotes) {
                    recordingHeldNotes[clampedNote] = RecordingNoteTracker(
                        noteId = newId,
                        startStep = snappedStart,
                        startTimeMs = System.currentTimeMillis()
                    )
                }
            }
        }
    }

    fun processNoteOff(midiNote: Int, source: String = "Keyboard") {
        val clampedNote = midiNote.coerceIn(0, 127)
        onAudioNoteOff(clampedNote)
        _activeNotes.update { it - clampedNote }

        // If recording live while playing, update note duration from actual held length quantized to grid
        val tracker = synchronized(recordingHeldNotes) { recordingHeldNotes.remove(clampedNote) }
        if (tracker != null) {
            val st = _state.value
            val stepMs = stepDurationMs(st.bpm).toDouble().coerceAtLeast(1.0)
            val elapsedMs = (System.currentTimeMillis() - tracker.startTimeMs).coerceAtLeast(1L)
            val rawSteps = max(1, (elapsedMs / stepMs).roundToInt())
            val q = st.quantization.stepDivision
            val quantizedDur = max(q, ((rawSteps + q / 2) / q) * q)
                .coerceAtMost((st.stepCount - tracker.startStep).coerceAtLeast(1))
                .coerceAtMost(16)

            _state.update { state ->
                state.copy(
                    notes = state.notes.map { n ->
                        if (n.id == tracker.noteId) n.copy(durationSteps = quantizedDur) else n
                    },
                    lastEventSummary = "$source · OFF ${MidiNoteUtils.noteName(clampedNote)} (len $quantizedDur)"
                )
            }
        }
    }

    fun togglePlayback() {
        if (_state.value.isPlaying) {
            stopPlayback()
        } else {
            val resumeStep = if (_state.value.isPaused && pausedStep >= 0) pausedStep else 0
            startPlayback(startAtStep = resumeStep)
        }
    }

    fun startPlayback(startAtStep: Int = 0) {
        sequencerJob?.cancel()
        pausedStep = -1
        val stepCount = _state.value.stepCount.coerceAtLeast(16)
        val initialStep = startAtStep.coerceIn(0, stepCount - 1)
        _state.update { it.copy(isPlaying = true, isPaused = false) }

        sequencerJob = scope.launch {
            var step = initialStep
            val scheduledReleases = mutableListOf<Pair<Int, Int>>() // (midiNote, releaseAtStep)

            while (isActive && _state.value.isPlaying) {
                val st = _state.value
                val currentStepCount = st.stepCount.coerceAtLeast(16)
                val stepMs = stepDurationMs(st.bpm)

                _state.update { it.copy(currentStep = step) }

                val releasing = scheduledReleases.filter { it.second == step }
                releasing.forEach { (note, _) ->
                    onAudioNoteOff(note)
                    _activeNotes.update { it - note }
                }
                scheduledReleases.removeAll(releasing.toSet())

                if (st.metronomeEnabled && step % 4 == 0) {
                    onMetronomeTick(step % 16 == 0)
                }

                val triggering = st.notes.filter { it.startStep == step }
                triggering.forEach { ev ->
                    onAudioNoteOn(ev.midiNote, ev.velocity)
                    _activeNotes.update { it + ev.midiNote }
                    val endStep = (step + ev.durationSteps.coerceAtLeast(1)) % currentStepCount
                    scheduledReleases.add(ev.midiNote to endStep)
                }

                delay(stepMs)
                step++
                if (step >= currentStepCount) {
                    if (st.isLooping) step = 0 else break
                }
            }

            synchronized(recordingHeldNotes) { recordingHeldNotes.clear() }
            onAudioAllNotesOff()
            _activeNotes.value = emptySet()
            _state.update { current ->
                if (current.isPaused) {
                    current.copy(isPlaying = false)
                } else {
                    current.copy(isPlaying = false, isPaused = false, currentStep = -1)
                }
            }
        }
    }

    fun pausePlayback() {
        if (!_state.value.isPlaying) return
        pausedStep = _state.value.currentStep.coerceAtLeast(0)
        _state.update { it.copy(isPlaying = false, isPaused = true) }
        sequencerJob?.cancel()
        sequencerJob = null
        synchronized(recordingHeldNotes) { recordingHeldNotes.clear() }
        onAudioAllNotesOff()
        _activeNotes.value = emptySet()
    }

    fun resumePlayback() {
        if (_state.value.isPlaying) return
        val step = if (_state.value.isPaused && pausedStep >= 0) pausedStep else 0
        startPlayback(startAtStep = step)
    }

    fun stopPlayback() {
        pausedStep = -1
        sequencerJob?.cancel()
        sequencerJob = null
        synchronized(recordingHeldNotes) { recordingHeldNotes.clear() }
        onAudioAllNotesOff()
        _activeNotes.value = emptySet()
        _state.update { it.copy(isPlaying = false, isPaused = false, currentStep = -1, stepRecordCursor = 0) }
    }

    /**
     * Synchronizes MIDI Workspace transport UI flags (`isPlaying`, `isPaused`, `currentStep`)
     * from the single authoritative unified audio engine transport clock (Phase 4.1) without
     * launching a competing coroutine sequencer loop.
     */
    fun syncExternalTransportState(
        isPlaying: Boolean,
        isPaused: Boolean,
        currentStep: Int
    ) {
        if (isPlaying || isPaused) {
            sequencerJob?.cancel()
            sequencerJob = null
        }
        _state.update { st ->
            val safeStep = when {
                !isPlaying && !isPaused -> -1
                currentStep >= 0 -> currentStep.coerceIn(0, st.stepCount.coerceAtLeast(16) - 1)
                else -> st.currentStep
            }
            if (st.isPlaying == isPlaying && st.isPaused == isPaused && st.currentStep == safeStep) {
                st
            } else {
                st.copy(
                    isPlaying = isPlaying,
                    isPaused = isPaused,
                    currentStep = safeStep
                )
            }
        }
    }

    fun syncExternalStep(step: Int) {
        _state.update { st ->
            if (!st.isPlaying && step >= 0) return@update st
            val safeStep = if (step < 0) -1 else step.coerceIn(0, st.stepCount.coerceAtLeast(16) - 1)
            if (st.currentStep == safeStep) st else st.copy(currentStep = safeStep)
        }
    }

    // --- Piano Roll Note Editing (Add, Select, Move, Resize, Velocity, Quantize) ---

    fun placeOrSelectNote(midiNote: Int, step: Int) {
        val st = _state.value
        val occupying = st.notes.firstOrNull {
            it.midiNote == midiNote && step in it.startStep until (it.startStep + it.durationSteps)
        }
        if (occupying != null) {
            if (occupying.id == st.selectedNoteId) {
                _state.update {
                    it.copy(
                        notes = it.notes.filterNot { n -> n.id == occupying.id },
                        selectedNoteId = null
                    )
                }
            } else {
                _state.update { it.copy(selectedNoteId = occupying.id) }
            }
            return
        }

        val q = st.quantization.stepDivision
        val snappedStart = quantizeStep(step, q, st.stepCount)
        val duration = q.coerceAtMost((st.stepCount - snappedStart).coerceAtLeast(1))
        val vel = if (st.velocityMode == VelocityMode.FIXED) st.fixedVelocity else 104
        val newNote = MidiNoteEvent(
            id = UUID.randomUUID().toString(),
            midiNote = midiNote.coerceIn(24, 108),
            startStep = snappedStart,
            durationSteps = duration,
            velocity = vel
        )
        _state.update { state ->
            state.copy(
                notes = state.notes + newNote,
                selectedNoteId = newNote.id,
                lastEventSummary = "Placed ${MidiNoteUtils.noteName(midiNote)} @ step ${snappedStart + 1}"
            )
        }
        auditionNoteBriefly(midiNote, vel)
    }

    fun selectNote(noteId: String?) {
        _state.update { it.copy(selectedNoteId = noteId) }
    }

    /**
     * Moves a note to a new pitch and start step (snapped to the active quantization grid).
     */
    fun moveNote(noteId: String, targetMidiNote: Int, targetStartStep: Int) {
        val st = _state.value
        val existing = st.notes.firstOrNull { it.id == noteId } ?: return
        val clampedPitch = targetMidiNote.coerceIn(24, 108)
        val q = st.quantization.stepDivision
        val maxStart = (st.stepCount - existing.durationSteps).coerceAtLeast(0)
        val snappedStep = quantizeStep(targetStartStep, q, st.stepCount).coerceIn(0, maxStart)

        if (existing.midiNote == clampedPitch && existing.startStep == snappedStep) return

        val pitchChanged = existing.midiNote != clampedPitch
        _state.update { state ->
            state.copy(
                notes = state.notes.map { n ->
                    if (n.id == noteId) n.copy(midiNote = clampedPitch, startStep = snappedStep) else n
                },
                selectedNoteId = noteId,
                lastEventSummary = "Moved ${MidiNoteUtils.noteName(clampedPitch)} → step ${snappedStep + 1}"
            )
        }
        if (pitchChanged) {
            auditionNoteBriefly(clampedPitch, existing.velocity)
        }
    }

    /**
     * Resizes a note's duration in steps (snapped to active quantization division, 1..16 steps).
     */
    fun resizeNote(noteId: String, targetDurationSteps: Int) {
        val st = _state.value
        val existing = st.notes.firstOrNull { it.id == noteId } ?: return
        val q = st.quantization.stepDivision
        val maxDur = (st.stepCount - existing.startStep).coerceIn(1, 16)
        val snappedDur = max(q, ((targetDurationSteps + q / 2) / q) * q).coerceIn(1, maxDur)

        if (existing.durationSteps == snappedDur) return

        _state.update { state ->
            state.copy(
                notes = state.notes.map { n ->
                    if (n.id == noteId) n.copy(durationSteps = snappedDur) else n
                },
                selectedNoteId = noteId,
                lastEventSummary = "Resized ${MidiNoteUtils.noteName(existing.midiNote)} → $snappedDur steps"
            )
        }
    }

    fun updateSelectedNoteVelocity(velocity: Int) {
        val id = _state.value.selectedNoteId ?: return
        val clamped = velocity.coerceIn(1, 127)
        _state.update { st ->
            st.copy(notes = st.notes.map { if (it.id == id) it.copy(velocity = clamped) else it })
        }
    }

    fun updateSelectedNoteDuration(durationSteps: Int) {
        val id = _state.value.selectedNoteId ?: return
        val st = _state.value
        val existing = st.notes.firstOrNull { it.id == id } ?: return
        val maxDur = (st.stepCount - existing.startStep).coerceIn(1, 16)
        val clamped = durationSteps.coerceIn(1, maxDur)
        _state.update { state ->
            state.copy(notes = state.notes.map { if (it.id == id) it.copy(durationSteps = clamped) else it })
        }
    }

    fun nudgeSelectedNote(deltaStep: Int, deltaPitch: Int) {
        val st = _state.value
        val note = st.notes.firstOrNull { it.id == st.selectedNoteId } ?: return
        val maxStart = (st.stepCount - note.durationSteps).coerceAtLeast(0)
        val newStep = (note.startStep + deltaStep).coerceIn(0, maxStart)
        val newPitch = (note.midiNote + deltaPitch).coerceIn(24, 108)
        _state.update { state ->
            state.copy(
                notes = state.notes.map { n ->
                    if (n.id == note.id) n.copy(startStep = newStep, midiNote = newPitch) else n
                }
            )
        }
        if (deltaPitch != 0) auditionNoteBriefly(newPitch, note.velocity)
    }

    fun quantizeAllNotes(): Int {
        val st = _state.value
        val q = st.quantization.stepDivision
        val quantized = st.notes.map { n ->
            val snappedStart = quantizeStep(n.startStep, q, st.stepCount)
            val maxDur = (st.stepCount - snappedStart).coerceIn(1, 16)
            val snappedDur = max(q, ((n.durationSteps + q / 2) / q) * q).coerceIn(1, maxDur)
            n.copy(startStep = snappedStart, durationSteps = snappedDur)
        }.distinctBy { it.midiNote to it.startStep }

        _state.update {
            it.copy(
                notes = quantized,
                lastEventSummary = "Quantized ${quantized.size} notes to ${st.quantization.label}"
            )
        }
        return quantized.size
    }

    fun deleteSelectedNote() {
        val id = _state.value.selectedNoteId ?: return
        _state.update { st ->
            st.copy(notes = st.notes.filterNot { it.id == id }, selectedNoteId = null)
        }
    }

    fun clearAllNotes() {
        _state.update { it.copy(notes = emptyList(), selectedNoteId = null, stepRecordCursor = 0) }
    }

    // --- Transport & Configuration ---

    fun setBpm(bpm: Int) {
        _state.update { it.copy(bpm = bpm.coerceIn(40, 240)) }
    }

    fun setQuantization(q: MidiQuantization) {
        _state.update { it.copy(quantization = q) }
    }

    fun setVelocityMode(mode: VelocityMode) {
        _state.update { it.copy(velocityMode = mode) }
    }

    fun setFixedVelocity(velocity: Int) {
        _state.update { it.copy(fixedVelocity = velocity.coerceIn(1, 127)) }
    }

    fun setKeyboardOctaveCount(octaves: Int) {
        val clampedCount = octaves.coerceIn(2, 5)
        _state.update { st ->
            val maxBase = (8 - clampedCount).coerceIn(1, 5)
            st.copy(
                keyboardOctaveCount = clampedCount,
                rollBaseOctave = st.rollBaseOctave.coerceAtMost(maxBase)
            )
        }
    }

    fun shiftRollOctave(delta: Int) {
        _state.update { st ->
            val maxBase = (8 - st.keyboardOctaveCount).coerceIn(2, 5)
            st.copy(rollBaseOctave = (st.rollBaseOctave + delta).coerceIn(1, maxBase))
        }
    }

    fun setStepCount(steps: Int) {
        val valid = normalizeStepCount(steps)
        _state.update { st ->
            st.copy(
                stepCount = valid,
                notes = st.notes.filter { it.startStep < valid }.map { n ->
                    n.copy(durationSteps = n.durationSteps.coerceAtMost(valid - n.startStep))
                }
            )
        }
    }

    fun toggleLoop() {
        _state.update { it.copy(isLooping = !it.isLooping) }
    }

    fun toggleRecording() {
        _state.update { it.copy(isRecording = !it.isRecording) }
    }

    fun setMetronomeEnabled(enabled: Boolean) {
        _state.update { it.copy(metronomeEnabled = enabled) }
    }

    fun loadSequence(
        projectId: Long?,
        projectName: String,
        bpm: Int,
        stepCount: Int,
        notes: List<MidiNoteEvent>
    ) {
        stopPlayback()
        _state.update {
            it.copy(
                currentProjectId = projectId,
                projectName = projectName,
                bpm = bpm.coerceIn(40, 240),
                stepCount = normalizeStepCount(stepCount),
                notes = notes,
                selectedNoteId = notes.firstOrNull()?.id,
                stepRecordCursor = 0
            )
        }
    }

    fun updateProjectMeta(projectId: Long, projectName: String) {
        _state.update { it.copy(currentProjectId = projectId, projectName = projectName) }
    }

    private fun normalizeStepCount(steps: Int): Int = when {
        steps >= 128 -> 128
        steps >= 64 -> 64
        steps >= 32 -> 32
        else -> 16
    }

    fun auditionPitch(midiNote: Int) {
        val clamped = midiNote.coerceIn(0, 127)
        val vel = if (_state.value.velocityMode == VelocityMode.FIXED) _state.value.fixedVelocity else 104
        auditionNoteBriefly(clamped, vel)
    }

    private fun auditionNoteBriefly(midiNote: Int, velocity: Int) {
        scope.launch {
            onAudioNoteOn(midiNote, velocity)
            delay(140L)
            onAudioNoteOff(midiNote)
        }
    }

    private fun stepDurationMs(bpm: Int): Long {
        return (60_000.0 / bpm.coerceIn(40, 240) / 4.0).toLong().coerceAtLeast(45L)
    }

    private fun quantizeStep(step: Int, division: Int, stepCount: Int): Int {
        val q = division.coerceAtLeast(1)
        val snapped = ((step + q / 2) / q) * q
        return snapped.coerceIn(0, (stepCount - q).coerceAtLeast(0))
    }
}
