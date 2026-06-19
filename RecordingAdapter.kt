package com.voicerecorder

import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.voicerecorder.databinding.ActivityRecordingDetailBinding
import com.voicerecorder.databinding.ItemRecordingBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

// ===================== ADAPTER =====================
class RecordingAdapter(
    private val onItemClick: (Recording) -> Unit,
    private val onDeleteClick: (Recording) -> Unit
) : ListAdapter<Recording, RecordingAdapter.ViewHolder>(DiffCallback()) {

    class ViewHolder(val binding: ItemRecordingBinding) : RecyclerView.ViewHolder(binding.root)

    class DiffCallback : DiffUtil.ItemCallback<Recording>() {
        override fun areItemsTheSame(old: Recording, new: Recording) = old.id == new.id
        override fun areContentsTheSame(old: Recording, new: Recording) = old == new
    }

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemRecordingBinding.inflate(
            android.view.LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val rec = getItem(position)
        holder.binding.apply {
            tvTitle.text = rec.title
            tvDuration.text = formatDuration(rec.duration)
            tvDate.text = SimpleDateFormat("dd MMM yyyy HH:mm", Locale("tr")).format(Date(rec.timestamp))
            tvFileSize.text = formatFileSize(rec.fileSize)

            root.setOnClickListener { onItemClick(rec) }
            btnDelete.setOnClickListener { onDeleteClick(rec) }
        }
    }

    private fun formatDuration(ms: Long): String {
        val m = (ms / 1000) / 60
        val s = (ms / 1000) % 60
        return String.format("%02d:%02d", m, s)
    }

    private fun formatFileSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

// ===================== DETAY / OYNATICI =====================
class RecordingDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRecordingDetailBinding
    private var mediaPlayer: MediaPlayer? = null
    private var isPlaying = false
    private val progressHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val repository by lazy { RecordingRepository(this) }
    private var recording: Recording? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRecordingDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Kayıt"

        val id = intent.getLongExtra("recording_id", -1)
        recording = repository.getRecordingById(id)
        recording?.let { bindUI(it) } ?: finish()
    }

    private fun bindUI(rec: Recording) {
        binding.apply {
            tvDetailTitle.text = rec.title
            tvDetailDate.text = SimpleDateFormat("dd MMMM yyyy, HH:mm:ss", Locale("tr")).format(Date(rec.timestamp))
            tvDetailSize.text = formatFileSize(rec.fileSize)
            tvTotalTime.text = formatDuration(rec.duration)

            btnPlayPause.setOnClickListener { togglePlayback(rec) }
            btnRename.setOnClickListener { showRenameDialog(rec) }
            btnShare.setOnClickListener { shareRecording(rec) }

            seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) mediaPlayer?.seekTo(progress)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }
    }

    private fun togglePlayback(rec: Recording) {
        if (!File(rec.filePath).exists()) {
            Toast.makeText(this, "Dosya bulunamadı", Toast.LENGTH_SHORT).show()
            return
        }
        if (isPlaying) pausePlayback() else startPlayback(rec)
    }

    private fun startPlayback(rec: Recording) {
        try {
            if (mediaPlayer == null) {
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(rec.filePath)
                    prepare()
                    binding.seekBar.max = duration
                    setOnCompletionListener { stopPlayback() }
                }
            }
            mediaPlayer?.start()
            isPlaying = true
            binding.btnPlayPause.setImageResource(R.drawable.ic_pause)
            updateProgress()
        } catch (e: Exception) {
            Toast.makeText(this, "Oynatılamadı: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pausePlayback() {
        mediaPlayer?.pause()
        isPlaying = false
        binding.btnPlayPause.setImageResource(R.drawable.ic_play)
        progressHandler.removeCallbacksAndMessages(null)
    }

    private fun stopPlayback() {
        mediaPlayer?.release()
        mediaPlayer = null
        isPlaying = false
        binding.btnPlayPause.setImageResource(R.drawable.ic_play)
        binding.seekBar.progress = 0
        binding.tvCurrentTime.text = "00:00"
        progressHandler.removeCallbacksAndMessages(null)
    }

    private fun updateProgress() {
        progressHandler.postDelayed({
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) {
                    binding.seekBar.progress = mp.currentPosition
                    binding.tvCurrentTime.text = formatDuration(mp.currentPosition.toLong())
                    updateProgress()
                }
            }
        }, 500)
    }

    private fun showRenameDialog(rec: Recording) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(rec.title)
            setSelection(text.length)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Kaydı Yeniden Adlandır")
            .setView(input)
            .setPositiveButton("Kaydet") { _, _ ->
                val newTitle = input.text.toString().trim()
                if (newTitle.isNotEmpty()) {
                    repository.renameRecording(rec.id, newTitle)
                    binding.tvDetailTitle.text = newTitle
                }
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun shareRecording(rec: Recording) {
        val file = File(rec.filePath)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            this, "$packageName.fileprovider", file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Kaydı Paylaş"))
    }

    private fun formatDuration(ms: Long): String {
        val m = (ms / 1000) / 60
        val s = (ms / 1000) % 60
        return String.format("%02d:%02d", m, s)
    }

    private fun formatFileSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1048576 -> "${bytes / 1024} KB"
        else -> String.format("%.1f MB", bytes / 1048576.0)
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }
}
