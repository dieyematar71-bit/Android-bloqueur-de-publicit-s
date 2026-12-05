package com.example.adblocker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors

class AdBlockVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.example.adblocker.START"
        const val ACTION_STOP = "com.example.adblocker.STOP"
        private const val CHANNEL_ID = "adblock_vpn_channel"
        private const val NOTIFICATION_ID = 101
        private const val UPSTREAM_DNS = "1.1.1.1"

        @Volatile
        var isRunning = false
            private set

        @Volatile
        var blockedCount = 0
            private set
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    private var vpnThread: Thread? = null
    private val executor = Executors.newCachedThreadPool()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            return START_NOT_STICKY
        }

        if (!isRunning) {
            HostBlocker.init(this)
            startForegroundServiceNotification()
            startVpn()
        }
        return START_STICKY
    }

    private fun startForegroundServiceNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Protection Anti-Pub",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }

        val pendingIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Bloqueur de publicités actif")
            .setContentText("Filtrage DNS local en cours sur vos applications")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()

        startForeground(NOTIFICATION_ID, notification)
    }

    private fun startVpn() {
        val builder = Builder()
            .setSession("Bouclier Pub Local")
            .addAddress("10.0.0.2", 32)
            .addDnsServer("10.0.0.1")
            .addRoute("10.0.0.1", 32)

        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        vpnInterface = builder.establish() ?: return
        isRunning = true

        vpnThread = Thread {
            val fd = vpnInterface?.fileDescriptor ?: return@Thread
            val inputStream = FileInputStream(fd)
            val outputStream = FileOutputStream(fd)
            val packet = ByteArray(32767)

            try {
                while (isRunning && !Thread.interrupted()) {
                    val length = inputStream.read(packet)
                    if (length > 0) {
                        val packetCopy = packet.copyOf(length)
                        executor.execute {
                            handleIpPacket(packetCopy, outputStream)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { start() }
    }

    private fun handleIpPacket(ipPacket: ByteArray, outputStream: FileOutputStream) {
        if (ipPacket.size < 28) return
        val version = (ipPacket[0].toInt() shr 4) and 0xF
        if (version != 4) return

        val ipHeaderLen = (ipPacket[0].toInt() and 0xF) * 4
        val protocol = ipPacket[9].toInt() and 0xFF
        if (protocol != 17) return

        if (ipPacket.size < ipHeaderLen + 8) return
        val destPort = ((ipPacket[ipHeaderLen + 2].toInt() and 0xFF) shl 8) or
                (ipPacket[ipHeaderLen + 3].toInt() and 0xFF)
        if (destPort != 53) return

        val udpPayloadOffset = ipHeaderLen + 8
        val dnsPayload = ipPacket.copyOfRange(udpPayloadOffset, ipPacket.size)
        val domain = extractDomainName(dnsPayload) ?: return

        val dnsResponse: ByteArray = if (HostBlocker.isBlocked(domain)) {
            blockedCount++
            buildNxDomainResponse(dnsPayload)
        } else {
            forwardDnsToUpstream(dnsPayload) ?: return
        }

        val responseIpPacket = buildIpv4UdpResponse(ipPacket, ipHeaderLen, dnsResponse)
        synchronized(outputStream) {
            try {
                outputStream.write(responseIpPacket)
            } catch (_: Exception) {
            }
        }
    }

    private fun extractDomainName(dns: ByteArray): String? {
        if (dns.size < 13) return null
        var pos = 12
        val sb = StringBuilder()
        while (pos < dns.size) {
            val len = dns[pos].toInt() and 0xFF
            if (len == 0) break
            if ((len and 0xC0) == 0xC0) break
            pos++
            if (pos + len > dns.size) return null
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(dns, pos, len, Charsets.US_ASCII))
            pos += len
        }
        return sb.toString().ifEmpty { null }
    }

    private fun buildNxDomainResponse(query: ByteArray): ByteArray {
        val response = query.copyOf()
        if (response.size >= 4) {
            response[2] = ((response[2].toInt() and 0x79) or 0x84).toByte()
            response[3] = 0x83.toByte()
        }
        return response
    }

    private fun forwardDnsToUpstream(dnsQuery: ByteArray): ByteArray? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            protect(socket)
            socket.soTimeout = 3000

            val upstreamAddr = InetAddress.getByName(UPSTREAM_DNS)
            val requestPacket = DatagramPacket(dnsQuery, dnsQuery.size, upstreamAddr, 53)
            socket.send(requestPacket)

            val buffer = ByteArray(4096)
            val responsePacket = DatagramPacket(buffer, buffer.size)
            socket.receive(responsePacket)

            buffer.copyOf(responsePacket.length)
        } catch (_: Exception) {
            null
        } finally {
            socket?.close()
        }
    }

    private fun buildIpv4UdpResponse(
        requestIp: ByteArray,
        ipHeaderLen: Int,
        udpPayload: ByteArray
    ): ByteArray {
        val udpLen = 8 + udpPayload.size
        val totalLen = ipHeaderLen + udpLen
        val out = ByteArray(totalLen)

        System.arraycopy(requestIp, 0, out, 0, ipHeaderLen)
        System.arraycopy(requestIp, 16, out, 12, 4)
        System.arraycopy(requestIp, 12, out, 16, 4)

        out[2] = ((totalLen shr 8) and 0xFF).toByte()
        out[3] = (totalLen and 0xFF).toByte()

        out[10] = 0
        out[11] = 0
        val ipChecksum = calculateChecksum(out, 0, ipHeaderLen)
        out[10] = ((ipChecksum shr 8) and 0xFF).toByte()
        out[11] = (ipChecksum and 0xFF).toByte()

        out[ipHeaderLen] = requestIp[ipHeaderLen + 2]
        out[ipHeaderLen + 1] = requestIp[ipHeaderLen + 3]
        out[ipHeaderLen + 2] = requestIp[ipHeaderLen]
        out[ipHeaderLen + 3] = requestIp[ipHeaderLen + 1]

        out[ipHeaderLen + 4] = ((udpLen shr 8) and 0xFF).toByte()
        out[ipHeaderLen + 5] = (udpLen and 0xFF).toByte()
        out[ipHeaderLen + 6] = 0
        out[ipHeaderLen + 7] = 0

        System.arraycopy(udpPayload, 0, out, ipHeaderLen + 8, udpPayload.size)
        return out
    }

    private fun calculateChecksum(buf: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        while (i < offset + length) {
            val word = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
            sum += word
            while ((sum shr 16) > 0) {
                sum = (sum and 0xFFFF) + (sum shr 16)
            }
            i += 2
        }
        return sum.inv().toInt() and 0xFFFF
    }

    private fun stopVpn() {
        isRunning = false
        vpnThread?.interrupt()
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        }
        vpnInterface = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopVpn()
        executor.shutdownNow()
        super.onDestroy()
    }
}
