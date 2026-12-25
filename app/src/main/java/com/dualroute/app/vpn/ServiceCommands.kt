package com.dualroute.app.vpn

/** A stop may clean its own resources but must never demote a later foreground start. */
internal class ServiceCommands {
    private var generation = 0L
    private var lastId = 0

    @Synchronized fun delivered(id: Int) { lastId = id }
    @Synchronized fun transition(promote: () -> Unit = {}): Long {
        promote()
        return ++generation
    }
    @Synchronized fun current(token: Long) = token == generation
    @Synchronized fun finish(token: Long, stop: (Int) -> Unit) {
        if (current(token)) stop(lastId)
    }
}

/** A second tap must invert the pending request, even before the first Intent is delivered. */
internal class ToggleTarget {
    private var serial = 0L
    private var pending: Boolean? = null

    @Synchronized fun running(actual: Boolean) = pending ?: actual

    @Synchronized fun submit(target: Boolean, send: (Long) -> Boolean) {
        val ticket = serial + 1
        if (send(ticket)) {
            serial = ticket
            pending = target
        }
    }

    @Synchronized fun complete(ticket: Long) {
        if (ticket == serial) pending = null
    }
}
