package com.voicerecorder

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.voicerecorder.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: RecordingAdapter
    private val repository by lazy { RecordingRepository(this) }

    private val requiredPermissions = mutableListOf(
        Manifest.permission.RECORD_AUDIO
    ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            showToast("İzinler verildi")
        } else {
            showToast("Kayıt için mikrofon izni gerekli")
        }
    }

    // Servisten gelen durum güncellemelerini dinler
    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = intent.getStringExtra(RecordingService.EXTRA_STATE) ?: return
            val elapsed = intent.getLongExtra(RecordingService.EXTRA_ELAPSED_MS, 0L)
            updateUiForState(state, elapsed)
            if (state == "stopped") loadRecordings()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)

        setupRecyclerView()
        setupButtons()
        checkPermissions()
    }

    override fun onResume() {
        super.onResume()
        LocalBroadcastManager.getInstance(this).registerReceiver(
            stateReceiver, IntentFilter(RecordingService.BROADCAST_STATE)
        )
        // Servis zaten kaydediyorsa UI'ı senkronize et
        if (RecordingService.isRecording) {
            updateUiForState(if (RecordingService.isPaused) "paused" else "recording", 0L)
        } else {
            updateUiForState("stopped", 0L)
        }
        loadRecordings()
    }

    override fun onPause() {
        super.onPause()
        LocalBroadcastManager.getInstance(this).unregisterReceiver(stateReceiver)
    }

    private fun setupRecyclerView() {
        adapter = RecordingAdapter(
            onItemClick = { rec ->
                val intent = Intent(this, RecordingDetailActivity::class.java)
                intent.putExtra("recording_id", rec.id)
                startActivity(intent)
            },
            onDeleteClick = { rec -> showDeleteDialog(rec) }
        )
        binding.rvRecordings.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }
    }

    private fun setupButtons() {
        binding.btnRecord.setOnClickListener {
            if (!allPermissionsGranted()) {
                permissionLauncher.launch(requiredPermissions.toTypedArray())
                return@setOnClickListener
            }
            val intent = Intent(this, RecordingService::class.java)
            intent.action = RecordingService.ACTION_START
            ContextCompat.startForegroundService(this, intent)
        }

        binding.btnPauseResume.setOnClickListener {
            val intent = Intent(this, RecordingService::class.java)
            intent.action = if (RecordingService.isPaused) RecordingService.ACTION_RESUME
                             else RecordingService.ACTION_PAUSE
            startService(intent)
        }

        binding.btnStop.setOnClickListener {
            val intent = Intent(this, RecordingService::class.java)
            intent.action = RecordingService.ACTION_STOP
            startService(intent)
        }
    }

    private fun updateUiForState(state: String, elapsedMs: Long) {
        when (state) {
            "recording" -> {
                binding.btnRecord.visibility = android.view.View.GONE
                binding.layoutActiveControls.visibility = android.view.View.VISIBLE
                binding.tvTimer.text = formatTime(elapsedMs)
                binding.tvRecordingStatus.text = "Kaydediliyor..."
                binding.btnPauseResume.text = "Duraklat"
                binding.recordingIndicator.visibility = android.view.View.VISIBLE
            }
            "paused" -> {
                binding.btnRecord.visibility = android.view.View.GONE
                binding.layoutActiveControls.visibility = android.view.View.VISIBLE
                binding.tvTimer.text = formatTime(elapsedMs)
                binding.tvRecordingStatus.text = "Duraklatıldı"
                binding.btnPauseResume.text = "Devam Et"
                binding.recordingIndicator.visibility = android.view.View.INVISIBLE
            }
            "stopped" -> {
                binding.btnRecord.visibility = android.view.View.VISIBLE
                binding.layoutActiveControls.visibility = android.view.View.GONE
                binding.tvTimer.text = "00:00"
            }
        }
    }

    private fun loadRecordings() {
        val recordings = repository.getAllRecordings()
        adapter.submitList(recordings)
        binding.tvEmptyState.visibility =
            if (recordings.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        binding.tvRecordingCount.text = "${recordings.size} kayıt"
    }

    private fun allPermissionsGranted(): Boolean = requiredPermissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkPermissions() {
        if (!allPermissionsGranted()) {
            permissionLauncher.launch(requiredPermissions.toTypedArray())
        }
    }

    private fun showDeleteDialog(recording: Recording) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Kaydı Sil")
            .setMessage("\"${recording.title}\" silinsin mi?")
            .setPositiveButton("Sil") { _, _ ->
                repository.deleteRecording(recording)
                loadRecordings()
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_delete_all) {
            android.app.AlertDialog.Builder(this)
                .setTitle("Tümünü Sil")
                .setMessage("Tüm kayıtlar kalıcı olarak silinsin mi?")
                .setPositiveButton("Sil") { _, _ ->
                    repository.deleteAllRecordings()
                    loadRecordings()
                }
                .setNegativeButton("İptal", null)
                .show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) String.format("%02d:%02d:%02d", h, m, s)
        else String.format("%02d:%02d", m, s)
    }

    private fun showToast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
