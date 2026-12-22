package app.outward.android.vpn

import android.net.DnsResolver
import android.net.Network
import android.os.CancellationSignal
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.LocalDNSTransport
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** Only the endpoint bootstrap transport uses this. User DNS stays inside TUN. */
internal class PhysicalDnsTransport(private val network: () -> Network?) : LocalDNSTransport {
    override fun raw() = true
    override fun lookup(ctx: ExchangeContext, network: String?, domain: String?) { ctx.errorCode(2) }
    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        val selected = network() ?: run { ctx.errnoCode(android.system.OsConstants.ENETUNREACH); return }
        val cancellation = CancellationSignal()
        val done = CountDownLatch(1)
        var answer: ByteArray? = null
        var code = 2
        ctx.onCancel { cancellation.cancel(); done.countDown() }
        try {
            DnsResolver.getInstance().rawQuery(selected, message,
                DnsResolver.FLAG_NO_CACHE_LOOKUP, Executor { it.run() }, cancellation,
                object : DnsResolver.Callback<ByteArray> {
                    override fun onAnswer(value: ByteArray, rcode: Int) { answer = value; code = rcode; done.countDown() }
                    override fun onError(error: DnsResolver.DnsException) { done.countDown() }
                })
            if (!done.await(5, TimeUnit.SECONDS) || cancellation.isCanceled) ctx.errnoCode(android.system.OsConstants.ETIMEDOUT)
            else answer?.let { ctx.rawSuccess(it) } ?: ctx.errorCode(code)
        } catch (_: Exception) { ctx.errorCode(2) }
        finally { cancellation.cancel() }
    }
}
