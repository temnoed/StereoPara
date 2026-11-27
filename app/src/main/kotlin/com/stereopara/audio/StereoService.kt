package com.stereopara.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.stereopara.R
import com.stereopara.model.Channel
import com.stereopara.model.ControlPacket
import com.stereopara.model.AudioPacket
import com.stereopara.network.NetworkUtils
import com.stereopara.network.UdpTransport
import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

class StereoService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var role: String = ""
    private var audioCapture: AudioCapture? = null
    private var mediaProjection: MediaProjection? = null

    // Slaves connected to this master: ip -> channel
    private val slaves = LinkedHashMap<String, Channel>()
    private val slaveLock = Any()

    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        role = intent?.getStringExtra("role") ?: ""
        Log.d("StereoPara", "onStartCommand role=$role")
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("Запуск..."))

        acquireLocks()

        running = true
        when (role) {
            "MASTER" -> {
                val resultCode = intent?.getIntExtra("resultCode", 0) ?: 0
                val data = intent?.getParcelableExtra<Intent>("data")
                startMaster(resultCode, data)
            }
            "SLAVE" -> {
                val ch = intent?.getStringExtra("channel") ?: "RIGHT"
                startSlave(Channel.valueOf(ch))
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        audioCapture?.stop()
        mediaProjection?.stop()
        releaseLocks()
        super.onDestroy()
    }

    // ---------- MASTER ----------

    private fun startMaster(resultCode: Int, data: Intent?) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpm.getMediaProjection(resultCode, data!!)
        Log.d("StereoPara", "MediaProjection obtained: ${mediaProjection != null}")
        audioCapture = AudioCapture(mediaProjection!!, 44100)
        if (audioCapture!!.start()) {
            Log.d("StereoPara", "AudioCapture started OK")
            updateNotification("Мастер: захват активен")
        } else {
            Log.e("StereoPara", "AudioCapture failed to start")
            updateNotification("Мастер: ошибка захвата")
            return
        }

        // Control channel listener (port 45454) for SLAVE_HELLO
        scope.launch {
            val ctrl = UdpTransport(45454)
            ctrl.open()
            while (running) {
                val r = ctrl.receive() ?: continue
                val text = String(r.first, 0, r.second).trim()
                val parsed = com.stereopara.model.ControlPacket.parse(text) ?: continue
                val cmd = parsed.first
                val arg = parsed.second
                if (cmd == com.stereopara.model.ControlPacket.SLAVE_HELLO) {
                    val ch = try { Channel.valueOf(arg) } catch (e: Exception) { Channel.RIGHT }
                    synchronized(slaveLock) {
                        slaves[r.third] = ch
                    }
                    ctrl.send(
                        com.stereopara.model.ControlPacket.masterAck(slaves.size).toByteArray(),
                        r.third, 45454
                    )
                    updateNotification("Мастер: слейв ${r.third} (${ch.name})")
                }
            }
            ctrl.close()
        }

        // Capture + forward loop
        scope.launch {
            val bufSize = 44100 * 2 * 2 / 50 // ~20ms stereo 16-bit
            val buffer = ByteArray(bufSize)
            val seq = intArrayOf(0)
            val startMs = System.currentTimeMillis()
            while (running) {
                val read = audioCapture!!.read(buffer)
                if (read <= 0) continue
                // read may be less than bufSize; process what we have
                val n = read
                // Split stereo into L and R mono
                val samples = n / 2 // total 16-bit samples (L+R)
                val frames = samples / 2
                val leftBytes = ByteArray(frames * 2)
                val rightBytes = ByteArray(frames * 2)
                for (i in 0 until frames) {
                    leftBytes[i * 2] = buffer[i * 4]
                    leftBytes[i * 2 + 1] = buffer[i * 4 + 1]
                    rightBytes[i * 2] = buffer[i * 4 + 2]
                    rightBytes[i * 2 + 1] = buffer[i * 4 + 3]
                }
                val ts = (System.currentTimeMillis() - startMs).toInt()

                val targets = synchronized(slaveLock) { slaves.toMap() }
                for ((ip, ch) in targets) {
                    val pcm = if (ch == Channel.LEFT) leftBytes else rightBytes
                    val pkt = AudioPacket.encode(seq[0], ts, pcm)
                    // send on port 45455
                    try {
                        val s = DatagramSocket()
                        val addr = InetAddress.getByName(ip)
                        s.send(DatagramPacket(pkt, pkt.size, addr, 45455))
                        s.close()
                    } catch (e: Exception) {
                        Log.e("StereoPara", "send error", e)
                    }
                }
                seq[0]++
            }
        }
    }

    // ---------- SLAVE ----------

    private fun startSlave(channel: Channel) {
        scope.launch {
            // Discover master = gateway IP
            val masterIp = NetworkUtils.getHotspotGatewayIp(this@StereoService)
            if (masterIp == null) {
                updateNotification("Слейв: нет шлюза")
                return@launch
            }

            // Send SLAVE_HELLO until MASTER_ACK
            val ctrl = UdpTransport(45454)
            ctrl.open()
            var acked = false
            while (running && !acked) {
                ctrl.send(
                    ControlPacket.slaveHello(channel).toByteArray(),
                    masterIp, 45454
                )
                // wait briefly for ack
                val r = ctrl.receive()
                if (r != null) {
                    val text = String(r.first, 0, r.second).trim()
                    val parsed = ControlPacket.parse(text)
                    if (parsed != null) {
                        val cmd = parsed.first
                        if (cmd == ControlPacket.MASTER_ACK) acked = true
                    }
                }
                if (!acked) delay(1000)
            }
            updateNotification("Слейв: подключен к $masterIp")

            // Audio receive + playback
            val jitter = JitterBuffer(
                capacitySamples = 44100 * 2 / 10,  // 200ms
                targetSamples = 44100 / 20          // 50ms
            )
            val player = AudioPlayer(44100, android.media.AudioFormat.CHANNEL_OUT_MONO)
            player.start()

            // Receive thread
            val recvSocket = DatagramSocket(45455)
            scope.launch {
                val buf = ByteArray(2048)
                var lastSeq = -1
                while (running) {
                    val pkt = DatagramPacket(buf, buf.size)
                    recvSocket.receive(pkt)
                    val decoded = AudioPacket.decode(pkt.data, pkt.length) ?: continue
                    val seq = decoded.first
                    val ts = decoded.second
                    val pcm = decoded.third
                    if (seq <= lastSeq) continue // drop late/duplicate
                    // detect gap -> insert silence
                    if (lastSeq >= 0 && seq > lastSeq + 1) {
                        val gap = seq - lastSeq - 1
                        val silence = ShortArray(gap * (pcm.size / 2)) // rough
                        jitter.write(silence)
                    }
                    lastSeq = seq
                    // convert bytes to shorts
                    val shorts = ShortArray(pcm.size / 2)
                    for (i in shorts.indices) {
                        shorts[i] = ((pcm[i * 2 + 1].toInt() shl 8) or (pcm[i * 2].toInt() and 0xFF)).toShort()
                    }
                    jitter.write(shorts)
                }
            }

            // Playback thread
            scope.launch {
                val chunk = 44100 / 50 // 20ms in samples
                while (running) {
                    val data = jitter.read(chunk)
                    player.write(data)
                }
            }

            ctrl.close()
        }
    }

    // ---------- helpers ----------

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, "StereoPara", NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("StereoPara")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StereoPara::WL")
        wakeLock?.acquire(10 * 60 * 1000L)
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "StereoPara::WiFi")
        wifiLock?.acquire()
    }

    private fun releaseLocks() {
        try { wakeLock?.release() } catch (_: Exception) {}
        try { wifiLock?.release() } catch (_: Exception) {}
    }

    companion object {
        const val CHANNEL_ID = "stereopara"
        const val NOTIF_ID = 1
    }
}
