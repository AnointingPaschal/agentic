package com.anointing.agentic

/**
 * The Agent Worker: one coordinator that runs a prompt job across the chosen
 * agents, like a worker queue — one agent at a time, with a visible state
 * for each, retry for failures, and cancel. It never starts on its own:
 * the user taps the shared prompt button. In fill-only mode it stops at a
 * filled chat and the user taps send there; in fill + send mode it also
 * clicks each site's own send button.
 */
enum class WorkerState { QUEUED, FILLING, FILLED, SENDING, SENT, FAILED, CANCELLED }

class WorkerJob(
    val prompt: String,
    val targets: List<Service>,
    val send: Boolean,
) {
    val states = LinkedHashMap<Service, WorkerState>().apply {
        targets.forEach { put(it, WorkerState.QUEUED) }
    }
    val log = mutableListOf<String>()
    var running = true
    var cancelled = false

    fun doneCount() = states.values.count {
        it == WorkerState.FILLED || it == WorkerState.SENT ||
            it == WorkerState.FAILED || it == WorkerState.CANCELLED
    }
    fun failed() = states.filterValues { it == WorkerState.FAILED }.keys.toList()
    fun summary(): String {
        val filled = states.values.count { it == WorkerState.FILLED }
        val sent = states.values.count { it == WorkerState.SENT }
        val failed = states.values.count { it == WorkerState.FAILED }
        return when {
            running -> "Worker running · ${doneCount()}/${targets.size}"
            cancelled -> "Worker cancelled · ${doneCount()}/${targets.size} done"
            sent > 0 && failed == 0 -> "Worker sent to $sent agent${if (sent == 1) "" else "s"}"
            filled > 0 && failed == 0 -> "Worker filled $filled chat${if (filled == 1) "" else "s"} · tap send in each"
            else -> "Worker finished · $sent sent, $filled filled, $failed failed"
        }
    }
}

class AgentWorker(private val host: MainActivity) {
    var job: WorkerJob? = null
        private set

    fun start(prompt: String, targets: List<Service>, send: Boolean) {
        cancel(silent = true)
        val newJob = WorkerJob(prompt, targets, send)
        job = newJob
        newJob.log.add("Job started · ${targets.size} agent(s) · ${if (send) "fill + send" else "fill only"}")
        host.onWorkerChanged()
        runNext(newJob, 0)
    }

    fun retryFailed() {
        val current = job ?: return
        val failed = current.failed()
        if (failed.isEmpty() || current.running) return
        start(current.prompt, failed, current.send)
    }

    fun cancel(silent: Boolean = false) {
        val current = job ?: return
        if (!current.running) return
        current.cancelled = true
        current.running = false
        current.states.keys.forEach { service ->
            val state = current.states[service]
            if (state == WorkerState.QUEUED || state == WorkerState.FILLING || state == WorkerState.SENDING) {
                current.states[service] = WorkerState.CANCELLED
                host.tileFor(service)?.cancelPending()
            }
        }
        current.log.add("Job cancelled by you")
        if (!silent) host.onWorkerChanged()
    }

    private fun runNext(job: WorkerJob, index: Int) {
        if (job.cancelled) return
        if (index >= job.targets.size) {
            job.running = false
            job.log.add("Job finished")
            host.onWorkerChanged()
            host.onWorkerFinished(job)
            return
        }
        val service = job.targets[index]
        val tile = host.tileFor(service)
        if (tile == null || tile.account == null) {
            job.states[service] = WorkerState.FAILED
            job.log.add("${service.label}: no account")
            host.onWorkerChanged()
            runNext(job, index + 1)
            return
        }
        job.states[service] = WorkerState.FILLING
        job.log.add("${service.label}: filling ${tile.account?.name}…")
        host.onWorkerChanged()
        tile.fill(job.prompt) { filled ->
            if (job.cancelled) return@fill
            if (!filled) {
                job.states[service] = WorkerState.FAILED
                job.log.add("${service.label}: could not fill (sign in first, then retry)")
                host.onWorkerChanged()
                runNext(job, index + 1)
                return@fill
            }
            host.onWorkerFilled(service, job.prompt)
            if (!job.send) {
                job.states[service] = WorkerState.FILLED
                job.log.add("${service.label}: filled · waiting for your tap on send")
                host.onWorkerChanged()
                runNext(job, index + 1)
                return@fill
            }
            job.states[service] = WorkerState.SENDING
            host.onWorkerChanged()
            // Brief pause so the site enables its send button after the fill.
            tile.postDelayed({
                if (job.cancelled) return@postDelayed
                tile.send { sent ->
                    if (job.cancelled) return@send
                    job.states[service] = if (sent) WorkerState.SENT else WorkerState.FILLED
                    job.log.add(
                        if (sent) "${service.label}: sent"
                        else "${service.label}: filled, send button not found · tap send yourself"
                    )
                    host.onWorkerChanged()
                    runNext(job, index + 1)
                }
            }, 600)
        }
    }
}
