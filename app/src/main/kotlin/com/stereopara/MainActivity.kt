package com.stereopara

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.stereopara.audio.AudioLevelMonitor
import com.stereopara.audio.SyncState
import com.stereopara.model.Channel
import com.stereopara.model.Role

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var roleGroup: RadioGroup
    private lateinit var channelGroup: RadioGroup
    private lateinit var syncGroup: View
    private lateinit var syncSeek: SeekBar
    private lateinit var syncLabel: TextView
    private lateinit var syncBuffer: TextView
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var levelLabel: TextView
    private lateinit var levelBar: ProgressBar
    private lateinit var levelText: TextView

    private val uiHandler = Handler(Looper.getMainLooper())
    private val levelTick = object : Runnable {
        override fun run() {
            val active = AudioLevelMonitor.running
            val vis = if (active) View.VISIBLE else View.GONE
            levelLabel.visibility = vis
            levelBar.visibility = vis
            levelText.visibility = vis
            if (active) {
                val pct = (AudioLevelMonitor.level * 100f).toInt().coerceIn(0, 100)
                levelBar.progress = pct
                levelText.text = "$pct%  (пакетов: ${AudioLevelMonitor.packets})"
                val st = AudioLevelMonitor.status
                levelLabel.text = if (st.isEmpty()) "Уровень звука" else st
            }
            if (syncGroup.visibility == View.VISIBLE) {
                updateSyncLabels()
            }
            uiHandler.postDelayed(this, 100)
        }
    }

    private var selectedRole = Role.NONE
    private var selectedChannel = Channel.RIGHT

    companion object {
        private const val REQ_MEDIA_PROJECTION = 1001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        roleGroup = findViewById(R.id.roleGroup)
        channelGroup = findViewById(R.id.channelGroup)
        syncGroup = findViewById(R.id.syncGroup)
        syncSeek = findViewById(R.id.syncSeek)
        syncLabel = findViewById(R.id.syncLabel)
        syncBuffer = findViewById(R.id.syncBuffer)
        startBtn = findViewById(R.id.startBtn)
        stopBtn = findViewById(R.id.stopBtn)
        levelLabel = findViewById(R.id.levelLabel)
        levelBar = findViewById(R.id.levelBar)
        levelText = findViewById(R.id.levelText)

        uiHandler.post(levelTick)

        syncSeek.progress = delayToProgress(SyncState.targetDelayMs)
        syncSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) setTargetDelay(progressToDelay(progress))
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        findViewById<Button>(R.id.syncEarlierBtn).setOnClickListener {
            setTargetDelay(SyncState.targetDelayMs - 10)
        }
        findViewById<Button>(R.id.syncLaterBtn).setOnClickListener {
            setTargetDelay(SyncState.targetDelayMs + 10)
        }
        findViewById<Button>(R.id.syncResetBtn).setOnClickListener {
            setTargetDelay(SyncState.DEFAULT_DELAY_MS)
        }

        roleGroup.setOnCheckedChangeListener { _, checkedId ->
            selectedRole = if (checkedId == R.id.masterRadio) Role.MASTER else Role.SLAVE
            val slave = selectedRole == Role.SLAVE
            channelGroup.visibility = if (slave) View.VISIBLE else View.GONE
            syncGroup.visibility = if (slave) View.VISIBLE else View.GONE
            if (slave) {
                syncSeek.progress = delayToProgress(SyncState.targetDelayMs)
                updateSyncLabels()
            }
        }

        channelGroup.setOnCheckedChangeListener { _, checkedId ->
            selectedChannel = if (checkedId == R.id.leftRadio) Channel.LEFT else Channel.RIGHT
        }

        startBtn.setOnClickListener { onStartClicked() }
        stopBtn.setOnClickListener { stopService(Intent(this, com.stereopara.audio.StereoService::class.java)) }
    }

    // SeekBar 0..38 maps to 20..400 ms in 10 ms steps.
    private fun delayToProgress(ms: Int): Int =
        ((ms - SyncState.MIN_DELAY_MS) / 10).coerceIn(0, 38)

    private fun progressToDelay(progress: Int): Int =
        SyncState.MIN_DELAY_MS + progress.coerceIn(0, 38) * 10

    private fun setTargetDelay(ms: Int) {
        val clamped = ms.coerceIn(SyncState.MIN_DELAY_MS, SyncState.MAX_DELAY_MS)
        SyncState.targetDelayMs = clamped
        val progress = delayToProgress(clamped)
        if (syncSeek.progress != progress) syncSeek.progress = progress
        updateSyncLabels()
    }

    private fun updateSyncLabels() {
        syncLabel.text = "Задержка Слейва: ${SyncState.targetDelayMs} мс"
        val buf = SyncState.bufferMs
        syncBuffer.text = if (buf > 0) "Буфер: $buf мс" else "Буфер: — мс"
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(levelTick)
        super.onDestroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        android.util.Log.e("StereoPara", "!!! onActivityResult: requestCode=$requestCode resultCode=$resultCode data=${data != null}")
        if (requestCode == REQ_MEDIA_PROJECTION) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                android.util.Log.e("StereoPara", "!!! Permission granted, starting service")
                startMasterService(resultCode, data)
            } else {
                android.util.Log.e("StereoPara", "!!! Permission denied or data null: resultCode=$resultCode")
                Toast.makeText(this, "Разрешение на захват звука отклонено", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun onStartClicked() {
        if (selectedRole == Role.NONE) {
            Toast.makeText(this, "Выберите роль: Мастер или Слейв", Toast.LENGTH_SHORT).show()
            return
        }
        if (selectedRole == Role.MASTER) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION)
        } else {
            startSlaveService()
        }
    }

    private fun startMasterService(resultCode: Int, data: Intent) {
        try {
            val intent = Intent(this, com.stereopara.audio.StereoService::class.java).apply {
                putExtra("role", "MASTER")
                putExtra("resultCode", resultCode)
                putExtra("data", data)
            }
            startForegroundService(intent)
            android.util.Log.d("StereoPara", "startForegroundService called")
            statusText.text = "Мастер запущен"
        } catch (e: Exception) {
            android.util.Log.e("StereoPara", "startMasterService failed", e)
            Toast.makeText(this, "Ошибка запуска: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun startSlaveService() {
        val intent = Intent(this, com.stereopara.audio.StereoService::class.java).apply {
            putExtra("role", "SLAVE")
            putExtra("channel", selectedChannel.name)
        }
        startForegroundService(intent)
        statusText.text = "Слейв запущен (${selectedChannel.name})"
    }
}
