package skobkin.bankrobber.processing

import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.storage.ProcessingRepository

/** What the screens get, so that none of them can forget to tell the processor of a change. */
class SignallingProcessing(
    private val processing: ProcessingRepository,
    private val processor: Processor,
) : ProcessingRepository by processing {
    override suspend fun change(transform: (ProcessingSettings) -> ProcessingSettings) =
        switching { processing.change(transform) }

    override suspend fun completeSwitch() = switching { processing.completeSwitch() }

    override suspend fun resetToOff() = switching { processing.resetToOff() }

    override suspend fun retryUnreadable() = switching { processing.retryUnreadable() }

    override suspend fun lookForMissed() = switching { processing.lookForMissed() }

    override suspend fun ignoreMissed() = switching { processing.ignoreMissed() }

    override suspend fun linkEvidence(eventIds: Set<String>, target: TransactionId, revision: Long, asItem: Boolean) =
        switching { processing.linkEvidence(eventIds, target, revision, asItem) }

    override suspend fun dismiss(eventIds: Set<String>, asItem: Boolean) =
        switching { processing.dismiss(eventIds, asItem) }

    override suspend fun leaveAllUncertain() = switching { processing.leaveAllUncertain() }

    override suspend fun leaveWaiting(eventIds: Set<String>) = switching { processing.leaveWaiting(eventIds) }

    override suspend fun markHandled(eventId: String?) = switching { processing.markHandled(eventId) }

    /** A tap, so the job starts anew too. */
    override suspend fun processPending() = telling({
        processor.opened()
        processor.switched()
    }) { processing.processPending() }

    private suspend fun <T> switching(change: suspend () -> T): T = telling(processor::switched, change)
}

/** Also after a failure, which may have left something stored. */
private suspend fun <T> telling(tell: () -> Unit, change: suspend () -> T): T = try {
    change()
} finally {
    tell()
}
