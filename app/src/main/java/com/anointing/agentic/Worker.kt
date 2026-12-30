package com.anointing.agentic

/**
 * The Agent Worker: one coordinator that runs a prompt job across the chosen
 * accounts (several accounts of one agent, or across agents), one at a time,
 * opening each account in the pane below the account grid as it works.
 * Every account of an agent shares that agent's brain and memory; the first
 * job to an account carries the brain packet so it stays consistent.
 * It never starts on its own: the user taps the shared prompt button.
 * Fill-only stops at a filled chat; fill + send also clicks send.
 */
enum class WorkerState { QUEUED, FILLING, FILLED, SENDING, SENT, FAILED, CANCELLED }

/** A file/image the user picked, attached to each target chat before filling. */
class WorkerAttachment(val name: String, val mime: String, val base64: String)

class WorkerJob(
    val prompt: String,
    val targets: List<Account>,
    val send: Boolean,
    val attachments: List<WorkerAttachment> = emptyList(),
) {
    val states = LinkedHashMap<String, WorkerState>().apply {
        targets.forEach { put(it.id, WorkerState.QUEUED) }
    }
    val log = mutableListOf<String>()
    var running = true
    var cancelled = false

    fun stateOf(account: Account) = states[account.id] ?: WorkerState.QUEUED
    fun doneCount() = states.values.count {
        it == WorkerState.FILLED || it == WorkerState.SENT ||
            it == WorkerState.FAILED || it == WorkerState.CANCELLED
    }
    fun failed() = targets.filter { states[it.id] == WorkerState.FAILED }
    fun summary(): String {
        val filled = states.values.count { it == WorkerState.FILLED }
        val sent = states.values.count { it == WorkerState.SENT }
        val failed = states.values.count { it == WorkerState.FAILED }
        return when {
            running -> "Worker running · ${doneCount()}/${targets.size} accounts"
            cancelled -> "Worker cancelled · ${doneCount()}/${targets.size} done"
            sent > 0 && failed == 0 -> "Worker sent to $sent account${if (sent == 1) "" else "s"}"
            filled > 0 && failed == 0 -> "Worker filled $filled chat${if (filled == 1) "" else "s"} · tap send in each"
            else -> "Worker finished · $sent sent, $filled filled, $failed failed"
        }
    }
}

class AgentWorker(private val host: MainActivity) {
    var job: WorkerJob? = null
        private set

    fun start(prompt: String, targets: List<Account>, send: Boolean, attachments: List<WorkerAttachment> = emptyList()) {
        cancel(silent = true)
        val newJob = WorkerJob(prompt, targets, send, attachments)
        job = newJob
        newJob.log.add("Job started · ${targets.size} account(s) · ${if (send) "fill + send" else "fill only"}")
        host.onWorkerChanged()
        runNext(newJob, 0)
    }

    fun retryFailed() {
        val current = job ?: return
        val failed = current.failed()
        if (failed.isEmpty() || current.running) return
        start(current.prompt, failed, current.send, current.attachments)
    }

    fun cancel(silent: Boolean = false) {
        val current = job ?: return
        if (!current.running) return
        current.cancelled = true
        current.running = false
        current.targets.forEach { account ->
            val state = current.states[account.id]
            if (state == WorkerState.QUEUED || state == WorkerState.FILLING || state == WorkerState.SENDING) {
                current.states[account.id] = WorkerState.CANCELLED
                host.tileForAccount(account).cancelPending()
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
        val account = job.targets[index]
        // Open this account in the pane below the account grid, then work it.
        host.openAccount(account, fromWorker = true)
        val tile = host.tileForAccount(account)
        job.states[account.id] = WorkerState.FILLING
        val withBrain = host.workerPromptFor(account, job.prompt)
        job.log.add(
            "${account.service.label} · ${account.name}: filling" +
                if (withBrain != job.prompt) " with brain packet…" else "…"
        )
        host.onWorkerChanged()
        val attachments = job.attachments
        if (attachments.isNotEmpty()) {
            job.log.add("${account.name}: attaching ${attachments.size} file(s)…")
            host.onWorkerChanged()
            tile.attachFiles(attachments) { attached ->
                if (job.cancelled) return@attachFiles
                job.log.add(
                    if (attached) "${account.name}: attached ${attachments.size} file(s)"
                    else "${account.name}: could not attach files — attach them manually"
                )
                host.onWorkerChanged()
                fillTarget(job, index, account, tile, withBrain)
            }
        } else {
            fillTarget(job, index, account, tile, withBrain)
        }
    }

    private fun fillTarget(
        job: WorkerJob, index: Int, account: Account, tile: Tile, withBrain: String,
    ) {
        if (job.prompt.isBlank()) {
            // Attachment-only: nothing to fill, just send if chosen.
            if (!job.send) {
                job.states[account.id] = WorkerState.FILLED
                job.log.add("${account.name}: attachment ready · tap send in the chat")
                host.onWorkerChanged()
                runNext(job, index + 1)
                return
            }
            job.states[account.id] = WorkerState.SENDING
            host.onWorkerChanged()
            tile.postDelayed({
                if (job.cancelled) return@postDelayed
                tile.send { sent ->
                    if (job.cancelled) return@send
                    job.states[account.id] = if (sent) WorkerState.SENT else WorkerState.FILLED
                    job.log.add(
                        if (sent) "${account.name}: attachment sent"
                        else "${account.name}: attachment ready, send button not found · tap send yourself"
                    )
                    host.onWorkerChanged()
                    runNext(job, index + 1)
                }
            }, 1200)
            return
        }
        tile.fill(withBrain) { filled ->
            if (job.cancelled) return@fill
            if (!filled) {
                job.states[account.id] = WorkerState.FAILED
                job.log.add("${account.name}: could not fill — ${tile.lastFillReason.ifBlank { "sign in first, then retry" }}")
                host.onWorkerChanged()
                runNext(job, index + 1)
                return@fill
            }
            host.onWorkerFilled(account, job.prompt)
            if (!job.send) {
                job.states[account.id] = WorkerState.FILLED
                job.log.add("${account.name}: filled · waiting for your tap on send")
                host.onWorkerChanged()
                runNext(job, index + 1)
                return@fill
            }
            job.states[account.id] = WorkerState.SENDING
            host.onWorkerChanged()
            tile.postDelayed({
                if (job.cancelled) return@postDelayed
                tile.send { sent ->
                    if (job.cancelled) return@send
                    job.states[account.id] = if (sent) WorkerState.SENT else WorkerState.FILLED
                    job.log.add(
                        if (sent) "${account.name}: sent"
                        else "${account.name}: filled, send button not found · tap send yourself"
                    )
                    host.onWorkerChanged()
                    runNext(job, index + 1)
                }
            }, 600)
        }
    }
}
