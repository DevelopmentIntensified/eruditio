package app.eruditio.intercept

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import app.eruditio.core.InterceptionDecision
import app.eruditio.core.Websites
import kotlinx.coroutines.runBlocking
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors

/**
 * Website interception without an AccessibilityService (ADR 0001, 0008).
 * A local-only VpnService claims one fake DNS address and routes nothing else,
 * so only DNS questions pass through here; all other traffic bypasses the VPN.
 * Each question is forwarded unchanged to the network's own resolver and the
 * answer returned untouched. When the name falls under a chosen website, the
 * pause screen is shown. Nothing is blocked, logged or sent anywhere.
 */
class DnsInterceptVpnService : VpnService() {

    private var tun: ParcelFileDescriptor? = null
    private var reader: Thread? = null
    private val pool = Executors.newFixedThreadPool(4)
    private val recent = mutableMapOf<String, Long>()
    @Volatile private var running = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) start()
        return START_STICKY
    }

    private fun start() {
        createChannel()
        startForeground(NOTIF_ID, notification())
        val upstream = underlyingDns()
        val fd = Builder()
            .setSession("Eruditio website pauses")
            .addAddress(CLIENT_ADDRESS, 32)
            .addDnsServer(FAKE_DNS)
            .addRoute(FAKE_DNS, 32)
            .setBlocking(true)
            .establish()
        if (fd == null) {
            stopSelf()
            return
        }
        tun = fd
        running = true
        reader = Thread({ pump(fd, upstream) }, "dns-intercept").also { it.start() }
        WatcherRuntime.log("website filter up (upstream=${upstream.hostAddress})")
    }

    /** The network's own resolver, read before the VPN exists; Cloudflare as a last resort. */
    private fun underlyingDns(): InetAddress {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val found = cm.activeNetwork?.let { cm.getLinkProperties(it)?.dnsServers }
            ?.firstOrNull { it.address.size == 4 }
        return found ?: InetAddress.getByName("1.1.1.1")
    }

    private fun pump(fd: ParcelFileDescriptor, upstream: InetAddress) {
        val input = FileInputStream(fd.fileDescriptor)
        val output = FileOutputStream(fd.fileDescriptor)
        val buf = ByteArray(32767)
        try {
            while (running) {
                val n = input.read(buf)
                if (n <= 0) continue
                val packet = buf.copyOf(n)
                pool.execute { handle(packet, upstream, output) }
            }
        } catch (_: Exception) {
            // TUN closed: the service is stopping.
        }
    }

    private fun handle(packet: ByteArray, upstream: InetAddress, output: FileOutputStream) {
        val q = DnsPacket.parse(packet) ?: return
        Websites.queryName(q.dns, q.dns.size)?.let { maybeIntercept(it) }
        val answer = try {
            DatagramSocket().use { s ->
                protect(s)
                s.soTimeout = 4000
                s.send(DatagramPacket(q.dns, q.dns.size, upstream, 53))
                val resp = DatagramPacket(ByteArray(4096), 4096)
                s.receive(resp)
                resp.data.copyOf(resp.length)
            }
        } catch (_: Exception) {
            return // the app retries; failing quietly beats blocking
        }
        val reply = DnsPacket.reply(packet, q, answer)
        synchronized(output) { runCatching { output.write(reply) } }
    }

    private fun maybeIntercept(host: String) {
        val domain = Websites.match(WebsiteTargets.domains(this), host) ?: return
        val now = SystemClock.elapsedRealtime()
        synchronized(recent) {
            val last = recent[domain]
            if (last != null && now - last < COOLDOWN_MILLIS) return
            recent[domain] = now
        }
        val key = WebsiteTargets.LOG_PREFIX + domain
        val container = (applicationContext as app.eruditio.EruditioApp).container
        when (runBlocking { container.sessions.onTargetAppOpened(key) }) {
            is InterceptionDecision.Intercept ->
                startActivity(
                    Intent(this, PauseActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(PauseActivity.EXTRA_TARGET, key),
                )
            InterceptionDecision.PassThrough -> Unit
        }
    }

    override fun onRevoke() {
        WebsiteTargets.setFilterEnabled(this, false)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        runCatching { tun?.close() }
        pool.shutdownNow()
        super.onDestroy()
    }

    private fun createChannel() {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Website pauses", NotificationManager.IMPORTANCE_MIN),
        )
    }

    private fun notification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Eruditio is watching for chosen websites")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, NOTIF_ID,
                    Intent(this, app.eruditio.MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setOngoing(true)
            .build()

    companion object {
        private const val CLIENT_ADDRESS = "10.111.222.1"
        private const val FAKE_DNS = "10.111.222.2"
        private const val COOLDOWN_MILLIS = 60_000L
        private const val NOTIF_ID = 4712
        private const val CHANNEL_ID = "eruditio-websites"
        private const val ACTION_STOP = "app.eruditio.action.STOP_WEBSITE_FILTER"

        /** Start the filter if the user already granted VPN consent; false when consent is needed. */
        fun startIfPermitted(context: Context): Boolean {
            if (prepare(context) != null) return false
            return runCatching {
                context.startForegroundService(Intent(context, DnsInterceptVpnService::class.java))
            }.isSuccess
        }

        fun stop(context: Context) {
            context.startService(Intent(context, DnsInterceptVpnService::class.java).setAction(ACTION_STOP))
        }
    }
}

/** Minimal IPv4/UDP framing for the DNS-only tunnel. */
internal object DnsPacket {
    class Query(val ihl: Int, val dns: ByteArray)

    fun parse(p: ByteArray): Query? {
        if (p.size < 28 || (p[0].toInt() shr 4) != 4) return null
        val ihl = (p[0].toInt() and 0x0f) * 4
        if (p[9].toInt() != 17 || p.size < ihl + 8) return null
        val dstPort = ((p[ihl + 2].toInt() and 0xff) shl 8) or (p[ihl + 3].toInt() and 0xff)
        if (dstPort != 53) return null
        return Query(ihl, p.copyOfRange(ihl + 8, p.size))
    }

    /** A reply packet to [request]: addresses and ports swapped, [dns] as payload. */
    fun reply(request: ByteArray, q: Query, dns: ByteArray): ByteArray {
        val ihl = q.ihl
        val total = ihl + 8 + dns.size
        val out = ByteArray(total)
        System.arraycopy(request, 0, out, 0, ihl + 8)
        System.arraycopy(request, 12, out, 16, 4) // src -> dst
        System.arraycopy(request, 16, out, 12, 4) // dst -> src
        System.arraycopy(request, ihl, out, ihl + 2, 2) // src port -> dst port
        System.arraycopy(request, ihl + 2, out, ihl, 2) // dst port -> src port
        out[2] = (total shr 8).toByte(); out[3] = total.toByte()
        val udpLen = 8 + dns.size
        out[ihl + 4] = (udpLen shr 8).toByte(); out[ihl + 5] = udpLen.toByte()
        out[ihl + 6] = 0; out[ihl + 7] = 0 // UDP checksum optional over IPv4
        System.arraycopy(dns, 0, out, ihl + 8, dns.size)
        out[10] = 0; out[11] = 0
        var sum = 0
        for (i in 0 until ihl step 2) sum += ((out[i].toInt() and 0xff) shl 8) or (out[i + 1].toInt() and 0xff)
        while (sum shr 16 != 0) sum = (sum and 0xffff) + (sum shr 16)
        val c = sum.inv() and 0xffff
        out[10] = (c shr 8).toByte(); out[11] = c.toByte()
        return out
    }
}
