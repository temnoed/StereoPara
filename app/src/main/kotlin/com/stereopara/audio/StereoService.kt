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
    private var audioPlayer: AudioPlayer? = null
    private var controlTransport: UdpTransport? = null
    private var slaveAudioSocket: DatagramSocket? = null

    // Slaves connected to this master: ip -> channel
    private val slaves = LinkedHashMap<String, Channel>()
    private val slaveLock = Any()

    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requestedRole = intent?.getStringExtra("role") ?: ""
        if (running && requestedRole == role) {
            Log.d("StereoPara", "already running as $role, ignoring duplicate start")
            return START_STICKY
        }
        role = requestedRole
        Log.d("StereoPara", "onStartCommand role=$role")
        createNotificationChannel()
        startForegroundWithType(role)

        acquireLocks()

        AudioLevelMonitor.start()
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
        AudioLevelMonitor.stop()
        scope.cancel()
        try { audioPlayer?.stop() } catch (_: Exception) {}
        try { controlTransport?.close() } catch (_: Exception) {}
        try { slaveAudioSocket?.close() } catch (_: Exception) {}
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
            AudioLevelMonitor.setStatus("Мастер: захват звука активен")
        } else {
            Log.e("StereoPara", "AudioCapture failed to start")
            updateNotification("Мастер: ошибка захвата")
            return
        }

        // Control channel listener (port 45454) for SLAVE_HELLO
        scope.launch {
            val ctrl = UdpTransport(45454)
            controlTransport = ctrl
            ctrl.open()
            while (running) {
                val r = ctrl.receive() ?: continue
                val text = String(r.first, 0, r.second).trim()
                val parsed = com.stereopara.model.ControlPacket.parse(text) ?: continue
                val cmd = parsed.first
                val arg = parsed.second
                if (cmd == com.stereopara.model.ControlPacket.SLAVE_HELLO) {
                    val ch = try { Channel.valueOf(arg) } catch (e: Exception) { Channel.RIGHT }
                    Log.d("StereoPara", "Master: SLAVE_HELLO from ${r.third} channel=$ch")
                    synchronized(slaveLock) {
                        slaves[r.third] = ch
                    }
                    ctrl.send(
                        com.stereopara.model.ControlPacket.masterAck(slaves.size).toByteArray(),
                        r.third, 45454
                    )
                    updateNotification("Мастер: слейв ${r.third} (${ch.name})")
                    AudioLevelMonitor.setStatus("Мастер: слейвов ${slaves.size} (${ch.name})")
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
            val sendSocket = try { DatagramSocket() } catch (e: Exception) {
                Log.e("StereoPara", "send socket create failed", e)
                null
            }
            val addrCache = HashMap<String, InetAddress>()
            try {
                while (running) {
                    val read = audioCapture!!.read(buffer)
                    if (read <= 0) continue
                    // read may be less than bufSize; process what we have
                    val n = read

                    // Update the on-screen level meter from what we captured.
                    AudioLevelMonitor.updateFromPcm16(buffer, 0, n)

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
                        try {
                            val addr = addrCache.getOrPut(ip) { InetAddress.getByName(ip) }
                            sendSocket?.send(DatagramPacket(pkt, pkt.size, addr, 45455))
                        } catch (e: Exception) {
                            Log.e("StereoPara", "send error", e)
                        }
                    }
                    seq[0]++
                }
            } finally {
                sendSocket?.close()
            }
        }
    }

    // ---------- SLAVE ----------

    private fun startSlave(channel: Channel) {
        scope.launch {
            // Discover master = gateway IP
            AudioLevelMonitor.setStatus("Слейв: поиск шлюза...")
            val masterIp = NetworkUtils.getHotspotGatewayIp(this@StereoService)
            Log.d("StereoPara", "Slave: gateway IP = $masterIp")
            if (masterIp == null) {
                Log.e("StereoPara", "Slave: no gateway found")
                updateNotification("Слейв: нет шлюза")
                AudioLevelMonitor.setStatus("Слейв: нет шлюза — подключитесь к Wi-Fi Мастера")
                return@launch
            }
            Log.d("StereoPara", "Slave: connecting to $masterIp")
            AudioLevelMonitor.setStatus("Слейв: шлюз $masterIp, ждём ответ Мастера...")

            // Send SLAVE_HELLO until MASTER_ACK
            val ctrl = UdpTransport(45454, soTimeoutMs = 1500)
            controlTransport = ctrl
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
                        if (cmd == ControlPacket.MASTER_ACK) {
                            acked = true
                            Log.d("StereoPara", "Slave: MASTER_ACK received")
                        }
                    }
                }
                if (!acked) delay(1000)
            }
            updateNotification("Слейв: подключен к $masterIp")
            AudioLevelMonitor.setStatus("Слейв: подключен к $masterIp")

            // Audio receive + playback
            // 2 s software buffer; the playback delay is controlled by SyncState.
            val jitter = JitterBuffer(capacitySamples = 44100 * 2)
            SyncState.bufferMs = 0
            val player = AudioPlayer(44100, android.media.AudioFormat.CHANNEL_OUT_MONO)
            audioPlayer = player
            player.start()

            // Receive thread
            val recvSocket = DatagramSocket(45455)
            slaveAudioSocket = recvSocket
            scope.launch {
                val buf = ByteArray(2048)
                var lastSeq = -1
                try {
                    while (running) {
                        val pkt = DatagramPacket(buf, buf.size)
                        recvSocket.receive(pkt)
                        val decoded = AudioPacket.decode(pkt.data, pkt.length) ?: continue
                        val seq = decoded.first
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
                        AudioLevelMonitor.updateFromShorts(shorts)
                        jitter.write(shorts)
                    }
                } catch (e: Exception) {
                    Log.d("StereoPara", "Slave: receive loop ended: ${e.message}")
                }
            }

            // Playback thread
            // Plays at 1.0x; slider changes only shift the phase by skipping a
            // short crossfaded fragment (earlier) or inserting silence (later).
            scope.launch {
                val sampleRate = 44100
                val chunk = sampleRate / 50 // 20 ms in samples
                val fade = sampleRate / 200 // 5 ms crossfade

                // Warm up the output pipeline now, while the prebuffer fills;
                // the first AudioTrack write after play() can otherwise stall
                // for the HAL startup time (~150 ms) and inflate the buffer.
                player.play()

                // Prebuffer up to the requested delay, following slider changes.
                while (running) {
                    val targetSamples = SyncState.targetDelayMs * sampleRate / 1000
                    SyncState.bufferMs = jitter.level * 1000 / sampleRate
                    if (jitter.level >= targetSamples) break
                    delay(10)
                }

                // Give the receive thread time to drain packets that queued in
                // the UDP socket while AudioTrack was being created, then trim
                // to the requested delay so the start is exact and near-live.
                delay(300)

                // Fill the already-running output queue with silence, then
                // trim the software buffer. The prime keeps the configured
                // delay from draining into AudioTrack once the loop starts.
                player.primeWithSilence()
                val startTargetSamples = SyncState.targetDelayMs * sampleRate / 1000
                val excess = jitter.level - startTargetSamples
                if (excess > 0) jitter.skip(excess)
                SyncState.bufferMs = jitter.level * 1000 / sampleRate

                var appliedTargetMs = SyncState.targetDelayMs

                while (running) {
                    val targetMs = SyncState.targetDelayMs
                    if (targetMs != appliedTargetMs) {
                        val deltaMs = targetMs - appliedTargetMs
                        if (deltaMs > 0) {
                            insertSilence(player, jitter, sampleRate, deltaMs, fade)
                        } else {
                            skipWithCrossfade(player, jitter, sampleRate, -deltaMs, fade)
                        }
                        appliedTargetMs = targetMs
                    }

                    val data = jitter.read(chunk)
                    player.write(data)
                    SyncState.bufferMs = jitter.level * 1000 / sampleRate
                }
            }

            ctrl.close()
        }
    }

    // ---------- helpers ----------

    /**
     * Add [delayMs] of latency without touching tempo: fade out the next short
     * fragment, insert silence, then fade the following fragment back in.
     */
    private fun insertSilence(
        player: AudioPlayer,
        jitter: JitterBuffer,
        sampleRate: Int,
        delayMs: Int,
        fadeSamples: Int
    ) {
        val out = jitter.read(fadeSamples)
        applyFade(out, fadeIn = false)
        player.write(out)

        val silenceSamples = delayMs * sampleRate / 1000
        if (silenceSamples > 0) {
            player.write(ByteArray(silenceSamples * 2))
        }

        val back = jitter.read(fadeSamples)
        applyFade(back, fadeIn = true)
        player.write(back)
    }

    /**
     * Remove [skipMs] of latency with a short crossfade so no click is heard.
     * Consumes fade + (skipMs - fade) + fade samples and emits fade samples,
     * i.e. the audio timeline is shortened by exactly [skipMs].
     */
    private fun skipWithCrossfade(
        player: AudioPlayer,
        jitter: JitterBuffer,
        sampleRate: Int,
        skipMs: Int,
        fadeSamples: Int
    ) {
        val targetSamples = skipMs * sampleRate / 1000
        if (targetSamples <= 0) return
        val fade = minOf(fadeSamples, targetSamples)
        val before = jitter.read(fade)
        jitter.skip(targetSamples - fade)
        val after = jitter.read(fade)

        val mixed = ByteArray(fade * 2)
        for (i in 0 until fade) {
            val a = readShortLe(before, i)
            val b = readShortLe(after, i)
            val gainOut = (fade - i).toFloat() / fade
            val gainIn = (i + 1).toFloat() / fade
            writeShortLe(mixed, i, (a * gainOut + b * gainIn).toInt())
        }
        player.write(mixed)
    }

    private fun applyFade(data: ByteArray, fadeIn: Boolean) {
        val samples = data.size / 2
        if (samples == 0) return
        for (i in 0 until samples) {
            val s = readShortLe(data, i)
            val gain = if (fadeIn) {
                (i + 1).toFloat() / samples
            } else {
                (samples - i).toFloat() / samples
            }
            writeShortLe(data, i, (s * gain).toInt())
        }
    }

    private fun readShortLe(data: ByteArray, index: Int): Int {
        val lo = data[index * 2].toInt() and 0xFF
        val hi = data[index * 2 + 1].toInt()
        return (hi shl 8) or lo
    }

    private fun writeShortLe(data: ByteArray, index: Int, value: Int) {
        data[index * 2] = (value and 0xFF).toByte()
        data[index * 2 + 1] = ((value shr 8) and 0xFF).toByte()
    }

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

    private fun startForegroundWithType(role: String) {
        val notification = buildNotification("Запуск...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fgType = if (role == "MASTER") {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            }
            startForeground(NOTIF_ID, notification, fgType)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "stereopara"
        const val NOTIF_ID = 1
    }
}
