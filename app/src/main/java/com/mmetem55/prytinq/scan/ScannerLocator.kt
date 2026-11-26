package com.mmetem55.prytinq.scan

import com.mmetem55.prytinq.scan.backend.EsclBackend
import com.mmetem55.prytinq.scan.backend.LedmBackend
import com.mmetem55.prytinq.driver.ipp.IppChannelFactory
import com.mmetem55.prytinq.driver.ipp.IppHttpClient

/** One place a scanner may answer: a byte channel plus the protocols worth trying on it, in order. */
class ScanEndpoint(val label: String, val factory: IppChannelFactory, val host: String, val protocols: List<ScanProtocol>)

/** Finds out which scanner dialect a device speaks by asking for its capabilities. */
object ScannerLocator {
    fun locate(endpoints: List<ScanEndpoint>): Pair<ScannerBackend, ScanCaps> {
        var last: Throwable? = null
        for (ep in endpoints) for (proto in ep.protocols) {
            val http = IppHttpClient(ep.factory, ep.host)
            val backend: ScannerBackend = if (proto == ScanProtocol.ESCL) EsclBackend(http) else LedmBackend(http, ep.host)
            try {
                val caps = backend.capabilities()
                ScanLog.add("scanner found: ${ep.label} / $proto")
                return backend to caps
            } catch (t: Throwable) {
                ScanLog.add("${ep.label} / $proto: ${t.message ?: t.javaClass.simpleName}")
                last = t
            }
        }
        throw ScanException(ScanException.Code.UNSUPPORTED, last?.message ?: "no scanner endpoint")
    }
}
