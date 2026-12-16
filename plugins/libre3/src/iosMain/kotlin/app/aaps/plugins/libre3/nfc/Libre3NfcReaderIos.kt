package app.aaps.plugins.libre3.nfc

import app.aaps.plugins.libre3.Libre3Log
import app.aaps.plugins.libre3.Libre3LogMarkers
import app.aaps.plugins.libre3.libre3HexUpper
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicReference
import kotlin.concurrent.Volatile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreNFC.NFCISO15693RequestFlagHighDataRate
import platform.CoreNFC.NFCISO15693TagProtocol
import platform.CoreNFC.NFCPollingISO15693
import platform.CoreNFC.NFCReaderSession
import platform.CoreNFC.NFCTagProtocol
import platform.CoreNFC.NFCTagReaderSession
import platform.CoreNFC.NFCTagReaderSessionDelegateProtocol
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.create
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_get_specific
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_queue_set_specific
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import platform.posix.memcpy

/**
 * iOS side of the NFC step. One [NFCTagReaderSession] polls for an ISO 15693 tag, checks that
 * the manufacturer is `0x7A`, then runs [Libre3NfcSession] unchanged.
 *
 * CoreNFC builds the request flag, the command byte and the manufacturer code. [splitLibre3NfcCustomCommand]
 * removes those from the frame [Libre3NfcSession] built, and only the body is passed to
 * `customCommandWithRequestFlag`. Apple's selector has one "Flag". The method inserts `0x7A` itself.
 *
 * ⚠️ ASYNC IMPACT: [Libre3NfcSession.scan] blocks until the tag answers. The block runs on
 * [workerQueue], a serial GCD queue that is not the main thread and not [delegateQueue].
 * Command completions are delivered on [delegateQueue]. Waiting for one on that queue would
 * deadlock, because the completion can never run. [await] refuses to wait when it is already
 * on [delegateQueue]. A timeout stops a wait that never gets its signal.
 *
 * One scan is enough. A second `A8` would replace the PIN the first scan just stored.
 * [scanFinished] and [scanBusy] drop any later tag. [invalidate] closes the sheet.
 *
 * When the list has more than one tag, this reader does not choose. [libre3NfcSeveralTagsInRange]
 * is that rule. The sheet asks for one sensor, then [NFCTagReaderSession.restartPolling] runs.
 * [Libre3NfcSession.scan] stays the only path that sends `A1`, then `A0` or `A8`, and it runs
 * only after a single tag is left. Nothing here is on unless a screen calls [start].
 *
 * ⚠️ ASYNC IMPACT: the retry is posted on [delegateQueue]. It does not wait, and it does not
 * touch [workerQueue]. A scan that has already started, or a sheet that has closed, is left alone.
 */
@OptIn(ExperimentalForeignApi::class)
class Libre3NfcReaderIos(private val session: Libre3NfcSession) {

    /** Delegate callbacks and command completions. Never block this queue. */
    private val delegateQueue = dispatch_queue_create("app.aaps.libre3.nfc.delegate", null)

    /** Where [Libre3NfcSession.scan] runs, and where the semaphore wait happens. */
    private val workerQueue = dispatch_queue_create("app.aaps.libre3.nfc.worker", null)

    private val delegate = TagDelegate()

    @Volatile
    private var activeSession: NFCTagReaderSession? = null

    @Volatile
    private var scanFinished = false

    @Volatile
    private var scanBusy = false

    /** Set when the user closes the sheet, so a command that then fails stays quiet. */
    @Volatile
    private var userCancelled = false

    private val epoch = AtomicInt(0)
    private val delivered = AtomicInt(0)

    @Volatile
    private var onResult: (Libre3NfcScanResult) -> Unit = {}

    @Volatile
    private var onError: (Libre3NfcFailure) -> Unit = {}

    @Volatile
    private var onUnavailable: () -> Unit = {}

    init {
        dispatch_queue_set_specific(delegateQueue, StableQueueKey.pointer, StableQueueKey.pointer, null)
    }

    /**
     * Opens the system NFC sheet and scans once.
     *
     * Call this from the main thread. Keep this object until the sheet closes: the session only
     * keeps a weak reference to its delegate. [onResult] and [onError] are called back on the main thread.
     * [onError] receives the reason. The English detail stays in the log.
     * [onUnavailable] is called when the build has no NFC Tag Reading entitlement. That is not a
     * failed scan of a sensor: a free Apple account cannot have the entitlement, and Libre 3
     * stays inactive.
     *
     * @return false when this iPhone cannot read NFC tags at all, so the screen can say so.
     *   A simulator takes this path. A second call while a scan is already running returns true
     *   and does not start another one.
     */
    fun start(
        onResult: (Libre3NfcScanResult) -> Unit,
        onError: (Libre3NfcFailure) -> Unit,
        onUnavailable: () -> Unit,
    ): Boolean {
        if (scanBusy && !scanFinished && activeSession != null) {
            Libre3Log.i("${Libre3LogMarkers.NFC}: scan already running")
            return true
        }
        val previous = activeSession
        activeSession = null
        previous?.invalidateSession()
        if (!NFCReaderSession.readingAvailable) {
            Libre3Log.e(
                "${Libre3LogMarkers.NFC}: NFC tag reading is not available on this iPhone. " +
                    "A simulator has no NFC radio. A device needs the NFC Tag Reading entitlement, " +
                    "which a free Apple account cannot have. Libre 3 stays inactive.",
            )
            return false
        }
        epoch.incrementAndGet()
        delivered.value = 0
        scanFinished = false
        scanBusy = false
        userCancelled = false
        this.onResult = onResult
        this.onError = onError
        this.onUnavailable = onUnavailable
        val created = NFCTagReaderSession(
            pollingOption = NFCPollingISO15693,
            delegate = delegate,
            queue = delegateQueue,
        )
        created.alertMessage = "Hold the top of the iPhone against the Libre 3 sensor."
        activeSession = created
        created.beginSession()
        Libre3Log.i("${Libre3LogMarkers.NFC}: reader on")
        return true
    }

    /**
     * Closes the sheet. Safe to call more than once, and safe to call while a scan is running.
     * A scan that was still talking to the tag then ends quietly, the same as the user closing
     * the sheet.
     */
    fun invalidate() {
        userCancelled = true
        val current = activeSession
        activeSession = null
        current?.invalidateSession()
        Libre3Log.i("${Libre3LogMarkers.NFC}: reader off")
    }

    private fun still(epochAtScan: Int): Boolean = epochAtScan == epoch.value && !userCancelled

    private fun runScan(
        nfcSession: NFCTagReaderSession,
        tag: NFCTagProtocol,
        iso: NFCISO15693TagProtocol,
        epochAtScan: Int,
    ) {
        if (!still(epochAtScan)) return
        try {
            awaitConnect(nfcSession, tag)
            if (!still(epochAtScan)) return
            // Checked again here, on the worker, so a command cannot go out if the code was wrong.
            if (!isLibreManufacturer(iso)) {
                deliverError(
                    nfcSession,
                    epochAtScan,
                    Libre3NfcFailure.NOT_A_LIBRE3_SENSOR,
                    "the tag manufacturer is not 0x7A",
                )
                return
            }
            val result = session.scan { frame -> transceive(iso, frame) }
            deliverResult(nfcSession, epochAtScan, result)
        } catch (closed: ScanClosed) {
            Libre3Log.i("${Libre3LogMarkers.NFC}: scan closed, ${closed.message}")
        } catch (unavailable: NfcUnavailable) {
            deliverUnavailable(epochAtScan, unavailable.message)
        } catch (error: Libre3NfcException) {
            deliverError(nfcSession, epochAtScan, error.failure, error.message)
        } catch (error: Exception) {
            deliverError(
                nfcSession,
                epochAtScan,
                Libre3NfcFailure.LINK_LOST,
                error.message ?: error::class.simpleName,
            )
        }
    }

    private fun transceive(iso: NFCISO15693TagProtocol, frame: ByteArray): ByteArray {
        val parts = splitLibre3NfcCustomCommand(frame)
        Libre3Log.i(
            "${Libre3LogMarkers.NFC}: command=0x${parts.code.libre3HexUpper()} " +
                "flags=0x${parts.flags.libre3HexUpper()} params=${parts.params.size}",
        )
        val answer = awaitCommand { done ->
            iso.customCommandWithRequestFlag(
                flags = requestFlags(parts.flags),
                customCommandCode = (parts.code.toInt() and 0xFF).toLong(),
                customRequestParameters = parts.params.toNsData(),
                completionHandler = done,
            )
        }
        val raw = answer.bytes
        // A0 and A8 answers carry the Bluetooth address and the PIN. The summary keeps the
        // length and the first three bytes, and leaves the rest out. Logged even when the
        // command failed.
        Libre3Log.i(
            "${Libre3LogMarkers.NFC}: response command=0x${parts.code.libre3HexUpper()} " +
                libre3NfcResponseLogSummary(parts.code, raw),
        )
        val error = answer.error
        if (error != null) throw exceptionFor(error)
        val bytes = raw ?: throw Libre3NfcException(
            "the sensor sent an empty answer",
            Libre3NfcFailure.LINK_LOST,
        )
        return Libre3NfcCommands.checkAnswerFlag(normalizeLibre3NfcIosAnswer(bytes))
    }

    private fun awaitConnect(nfcSession: NFCTagReaderSession, tag: NFCTagProtocol) {
        awaitSignal { done ->
            nfcSession.connectToTag(tag) { error -> done(error) }
        }
    }

    private fun awaitCommand(start: (completion: (NSData?, NSError?) -> Unit) -> Unit): CommandAnswer {
        val payload = AtomicReference<ByteArray?>(null)
        val failure = AtomicReference<NSError?>(null)
        awaitSignal { done ->
            start { data, error ->
                failure.value = error
                payload.value = data?.toByteArray()
                done(null)
            }
        }
        return CommandAnswer(payload.value, failure.value)
    }

    /**
     * Blocks [workerQueue] until [start] signals, or until [COMMAND_WAIT_NS].
     *
     * Must not be called on [delegateQueue]. The completion that signals runs there.
     */
    private fun awaitSignal(start: (done: (NSError?) -> Unit) -> Unit) {
        check(dispatch_get_specific(StableQueueKey.pointer) == null) {
            "NFC command waited on the delegate queue"
        }
        val failure = AtomicReference<NSError?>(null)
        val done = dispatch_semaphore_create(0)
        start { error ->
            failure.value = error
            dispatch_semaphore_signal(done)
        }
        if (dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, COMMAND_WAIT_NS)) != 0L) {
            throw Libre3NfcException("the sensor did not answer in time", Libre3NfcFailure.LINK_LOST)
        }
        val error = failure.value
        if (error != null) throw exceptionFor(error)
    }

    private fun exceptionFor(error: NSError): Exception {
        if (userCancelled || isSessionInvalidated(error)) return ScanClosed()
        return when (val mapped = mapLibre3NfcCoreError(nfcDomain(error), error.code)) {
            Libre3NfcCoreError.Cancelled -> {
                userCancelled = true
                ScanClosed()
            }
            is Libre3NfcCoreError.EntitlementMissing -> NfcUnavailable(mapped.message)
            is Libre3NfcCoreError.Failed -> Libre3NfcException(mapped.message, mapped.failure)
        }
    }

    private fun isSessionInvalidated(error: NSError): Boolean =
        isLibre3NfcErrorDomain(nfcDomain(error)) &&
            error.code == Libre3NfcCoreErrorCodes.SESSION_INVALIDATED.toLong()

    private fun nfcDomain(error: NSError): String = error.domain ?: ""

    private fun deliverResult(nfcSession: NFCTagReaderSession, epochAtScan: Int, result: Libre3NfcScanResult) {
        if (!still(epochAtScan)) return
        if (!delivered.compareAndSet(0, 1)) return
        scanFinished = true
        nfcSession.alertMessage = "Sensor read."
        nfcSession.invalidateSession()
        val callback = onResult
        dispatch_async(dispatch_get_main_queue()) { callback(result) }
    }

    private fun deliverError(
        nfcSession: NFCTagReaderSession,
        epochAtScan: Int,
        failure: Libre3NfcFailure,
        message: String?,
    ) {
        if (!still(epochAtScan)) return
        if (!delivered.compareAndSet(0, 1)) return
        Libre3Log.e("${Libre3LogMarkers.ERROR}: NFC scan failed, ${message ?: failure.name}")
        nfcSession.invalidateSessionWithErrorMessage(sheetMessage(failure))
        val callback = onError
        dispatch_async(dispatch_get_main_queue()) { callback(failure) }
    }

    private fun deliverUnavailable(epochAtScan: Int, message: String?) {
        if (epochAtScan != epoch.value) return
        if (!delivered.compareAndSet(0, 1)) return
        val text = message ?: Libre3NfcCoreErrorCodes.ENTITLEMENT_MESSAGE
        Libre3Log.e("${Libre3LogMarkers.ERROR}: $text")
        val callback = onUnavailable
        dispatch_async(dispatch_get_main_queue()) { callback() }
    }

    private fun isLibreManufacturer(iso: NFCISO15693TagProtocol): Boolean =
        iso.icManufacturerCode.toLong() == LIBRE_MANUFACTURER

    private fun requestFlags(flags: Byte) =
        if (flags == Libre3NfcUids.REQUEST_FLAG) {
            NFCISO15693RequestFlagHighDataRate
        } else {
            throw Libre3NfcException(
                "unexpected NFC request flag 0x${flags.libre3HexUpper()}",
                Libre3NfcFailure.LINK_LOST,
            )
        }

    private fun sheetMessage(failure: Libre3NfcFailure): String = when (failure) {
        Libre3NfcFailure.NOT_A_LIBRE3_SENSOR -> "That is not a Libre 3 sensor."
        Libre3NfcFailure.SENSOR_REFUSED -> "The sensor did not accept the scan."
        Libre3NfcFailure.LINK_LOST -> "Hold the iPhone still on the sensor."
        Libre3NfcFailure.PHONE_STORAGE_FAILED -> "This iPhone could not save the sensor."
        Libre3NfcFailure.SAME_SENSOR_OTHER_SLOT -> "This sensor is already used by the other slot."
    }

    private inner class TagDelegate : NSObject(), NFCTagReaderSessionDelegateProtocol {

        override fun tagReaderSessionDidBecomeActive(session: NFCTagReaderSession) {
            Libre3Log.i("${Libre3LogMarkers.NFC}: sheet active")
        }

        override fun tagReaderSession(session: NFCTagReaderSession, didDetectTags: List<*>) {
            if (session != activeSession) return
            if (scanFinished || scanBusy) {
                Libre3Log.i("${Libre3LogMarkers.NFC}: extra tag ignored")
                return
            }
            if (libre3NfcSeveralTagsInRange(didDetectTags.size)) {
                askForOneSensor(session, didDetectTags.size)
                return
            }
            scanBusy = true
            val epochAtScan = epoch.value
            val chosen = chooseLibreTag(didDetectTags)
            if (chosen == null) {
                deliverError(
                    session,
                    epochAtScan,
                    Libre3NfcFailure.NOT_A_LIBRE3_SENSOR,
                    "the tag is not a Libre 3 sensor",
                )
                return
            }
            session.alertMessage = "Reading the sensor. Hold still."
            val (tag, iso) = chosen
            // Leave this queue before waiting. Completions are delivered here.
            dispatch_async(workerQueue) { runScan(session, tag, iso, epochAtScan) }
        }

        override fun tagReaderSession(session: NFCTagReaderSession, didInvalidateWithError: NSError) {
            if (session != activeSession) return
            activeSession = null
            val mapped = mapLibre3NfcCoreError(nfcDomain(didInvalidateWithError), didInvalidateWithError.code)
            when (mapped) {
                Libre3NfcCoreError.Cancelled -> {
                    userCancelled = true
                    if (delivered.compareAndSet(0, 1)) {
                        Libre3Log.i("${Libre3LogMarkers.NFC}: the sheet was closed")
                    }
                }
                is Libre3NfcCoreError.EntitlementMissing -> {
                    if (delivered.compareAndSet(0, 1)) {
                        Libre3Log.e("${Libre3LogMarkers.ERROR}: ${mapped.message}")
                        val callback = onUnavailable
                        dispatch_async(dispatch_get_main_queue()) { callback() }
                    }
                }
                is Libre3NfcCoreError.Failed -> {
                    if (delivered.compareAndSet(0, 1)) {
                        Libre3Log.e("${Libre3LogMarkers.ERROR}: NFC scan failed, ${mapped.message}")
                        val failure = mapped.failure
                        val callback = onError
                        dispatch_async(dispatch_get_main_queue()) { callback(failure) }
                    }
                }
            }
        }
    }

    /**
     * Shows [LIBRE3_NFC_ONE_SENSOR_MESSAGE], then polls again. Does not connect, and does
     * not set [scanBusy], so the next single tag can still be read.
     *
     * ⚠️ ASYNC IMPACT: the pause is half a second, on [delegateQueue] only. Polling restarts
     * there. Calling [NFCTagReaderSession.restartPolling] in this callback can detect the
     * same tags again before the sheet shows the line.
     */
    private fun askForOneSensor(session: NFCTagReaderSession, tagCount: Int) {
        Libre3Log.i("${Libre3LogMarkers.NFC}: $tagCount tags in range, ask for one sensor")
        session.alertMessage = LIBRE3_NFC_ONE_SENSOR_MESSAGE
        val epochAtDetect = epoch.value
        val retryAt = dispatch_time(DISPATCH_TIME_NOW, SEVERAL_TAGS_RETRY_NS)
        dispatch_after(retryAt, delegateQueue) {
            val closed = session != activeSession || epochAtDetect != epoch.value || userCancelled
            if (closed || scanFinished || scanBusy) return@dispatch_after
            session.alertMessage = LIBRE3_NFC_ONE_SENSOR_MESSAGE
            session.restartPolling()
        }
    }

    private fun chooseLibreTag(detected: List<*>): Pair<NFCTagProtocol, NFCISO15693TagProtocol>? {
        // A longer list is refused here as well. The caller polls again instead. This
        // stops a later edit from activating whichever Libre tag happens to be first.
        if (detected.size != 1) return null
        val tag = detected[0] as? NFCTagProtocol ?: return null
        // Apple's method is asISO15693Tag. Kotlin/Native spells it asNFCISO15693Tag.
        val iso = tag.asNFCISO15693Tag() ?: return null
        val code = iso.icManufacturerCode.toLong()
        Libre3Log.i("${Libre3LogMarkers.NFC}: tag manufacturer=0x${code.toString(16)}")
        if (code != LIBRE_MANUFACTURER) return null
        return tag to iso
    }

    private companion object {

        /** How long one connect or one custom command may block the worker. Five seconds. */
        const val COMMAND_WAIT_NS = 5_000_000_000L

        /** How long the "one sensor" line stays up before polling starts again. Half a second. */
        const val SEVERAL_TAGS_RETRY_NS = 500_000_000L

        /** [Libre3NfcUids.MANUFACTURER] as the unsigned value CoreNFC reports. */
        const val LIBRE_MANUFACTURER = 0x7AL
    }
}

/** Bytes from one custom command, and the error when CoreNFC reported one. */
private class CommandAnswer(val bytes: ByteArray?, val error: NSError?)

/** The sheet was closed, or the session went away. Not a failure to show. */
private class ScanClosed : Exception("the NFC sheet was closed")

/** The build cannot use NFC. The screen is told through [Libre3NfcReaderIos.start]'s unavailable callback. */
private class NfcUnavailable(message: String) : Exception(message)

/**
 * One queue key for every reader. Each reader still has its own delegate queue. The key only
 * answers "is this thread that queue?", so one [StableRef] is enough for the life of the process.
 */
@OptIn(ExperimentalForeignApi::class)
private object StableQueueKey {
    private val ref = StableRef.create(this)
    val pointer = ref.asCPointer()
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    val source = bytes ?: return ByteArray(0)
    val out = ByteArray(size)
    out.usePinned { pinned ->
        memcpy(pinned.addressOf(0), source, length)
    }
    return out
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNsData(): NSData {
    if (isEmpty()) return NSData()
    return usePinned { pinned ->
        NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
    }
}
