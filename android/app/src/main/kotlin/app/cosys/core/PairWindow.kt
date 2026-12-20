package app.cosys.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * When this phone accepts pairing: only while the Pair a Mac screen is in front, one Mac at a time, and only a few
 * tries. Each try gives someone in the middle a one in a million chance of matching codes, so tries can't be unlimited.
 */
object PairWindow {
    enum class State { Closed, Open, TooManyTries }

    const val MAX_TRIES = 5

    private val _state = MutableStateFlow(State.Closed)
    val state: StateFlow<State> = _state
    private var tries = 0
    private var busy = false

    @Synchronized fun open() { tries = 0; _state.value = State.Open }

    /** A pairing already under way carries on: the user still has to confirm its code. */
    @Synchronized fun close() { _state.value = State.Closed }

    /** Takes the one pairing slot, or returns false if pairing isn't allowed now. Every true needs an [end]. */
    @Synchronized fun begin(): Boolean {
        if (_state.value != State.Open || busy) return false
        tries++
        busy = true
        return true
    }

    @Synchronized fun end(paired: Boolean) {
        busy = false
        if (_state.value != State.Open) return
        if (paired) _state.value = State.Closed
        else if (tries >= MAX_TRIES) _state.value = State.TooManyTries
    }
}
