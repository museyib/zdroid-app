package az.inci.zdroid.ui.common

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Holds an ERP document's lock while its screen is in view, as legacy did: taken when the screen
 * comes into view, given back when it leaves it or the phone is put away. Locks never expire
 * (the desktop ERP shares them), so one left behind keeps others out until its owner returns.
 *
 * @param scope      the screen's scope (opening stops when the screen goes)
 * @param background outlives the screen, so leaving it still gives the lock back
 */
class LockKeeper(
    private val scope: CoroutineScope,
    private val background: CoroutineScope,
    private val lock: suspend () -> Unit,
    private val unlock: suspend () -> Unit,
) {
    /** The lock is held: changes may be sent. */
    var held = false
        private set

    private var opening: Job? = null
    private var pendingUnlock: Job? = null
    private var asked = false

    /** Runs [open] (once at a time); it calls [acquire] if the document needs the lock. */
    fun start(open: suspend () -> Unit) {
        if (opening?.isActive == true) return
        opening = scope.launch {
            pendingUnlock?.join()   // a release still on its way must not undo the new lock
            open()
        }
    }

    /** Takes the lock; throws as the lock call does (for example 409 document_locked). */
    suspend fun acquire() {
        asked = true
        lock()
        held = true
    }

    /** Gives the lock back. Left while the lock was being asked for, it may be granted after all. */
    fun stop() {
        val mayHold = held || (opening?.isActive == true && asked)
        opening?.cancel()
        held = false
        asked = false
        // Releasing a lock one does not hold changes nothing on the server.
        if (mayHold) pendingUnlock = background.launch { unlock() }
    }
}
