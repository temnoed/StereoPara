package com.stereopara

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Button
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.stereopara.model.Channel
import com.stereopara.model.Role

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var roleGroup: RadioGroup
    private lateinit var channelGroup: RadioGroup
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button

    private var selectedRole = Role.NONE
    private var selectedChannel = Channel.RIGHT

    private val projectionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startMasterService(result.resultCode, result.data!!)
        } else {
            Toast.makeText(this, "Разрешение на захват звука отклонено", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        roleGroup = findViewById(R.id.roleGroup)
        channelGroup = findViewById(R.id.channelGroup)
        startBtn = findViewById(R.id.startBtn)
        stopBtn = findViewById(R.id.stopBtn)

        roleGroup.setOnCheckedChangeListener { _, checkedId ->
            selectedRole = if (checkedId == R.id.masterRadio) Role.MASTER else Role.SLAVE
            channelGroup.visibility = if (selectedRole == Role.SLAVE) android.view.View.VISIBLE else android.view.View.GONE
        }

        channelGroup.setOnCheckedChangeListener { _, checkedId ->
            selectedChannel = if (checkedId == R.id.leftRadio) Channel.LEFT else Channel.RIGHT
        }

        startBtn.setOnClickListener { onStartClicked() }
        stopBtn.setOnClickListener { stopService(Intent(this, com.stereopara.audio.StereoService::class.java)) }
    }

    private fun onStartClicked() {
        if (selectedRole == Role.NONE) {
            Toast.makeText(this, "Выберите роль: Мастер или Слейв", Toast.LENGTH_SHORT).show()
            return
        }
        if (selectedRole == Role.MASTER) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            startSlaveService()
        }
    }

    private fun startMasterService(resultCode: Int, data: Intent) {
        val intent = Intent(this, com.stereopara.audio.StereoService::class.java).apply {
            putExtra("role", "MASTER")
            putExtra("resultCode", resultCode)
            putExtra("data", data)
        }
        startForegroundService(intent)
        statusText.text = "Мастер запущен"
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
