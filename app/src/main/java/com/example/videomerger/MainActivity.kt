package com.example.videomerger

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.videomerger.databinding.ActivityMainBinding
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private lateinit var adapter: VideoAdapter
    private lateinit var itemTouchHelper: ItemTouchHelper

    private var player: ExoPlayer? = null

    /** 拖拽进行中：期间不接受外部列表刷新，避免打断动画/错位。 */
    private var dragging = false

    /** 当前播放器播放列表对应的 Uri 顺序，用于避免无意义地重建播放列表。 */
    private var currentPlaylistUris: List<Uri> = emptyList()

    private val pickVideos = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        uris.forEach { uri ->
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        viewModel.addClips(uris)
    }

    /** Android 6–10：请求写外部存储运行时权限。 */
    private val requestWritePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startMergeToTarget() else onStoragePermissionDenied()
    }

    /** Android 11+：从「所有文件访问」设置页返回后重新检查。 */
    private val manageAllFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (hasStorageAccess()) startMergeToTarget() else onStoragePermissionDenied()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupPlayer()
        setupList()
        setupButtons()
        observeState()
    }

    private fun setupPlayer() {
        player = ExoPlayer.Builder(this).build().also {
            binding.playerView.player = it
        }
    }

    private fun setupList() {
        adapter = VideoAdapter(
            onClick = { position, _ -> seekToClip(position) },
            onDelete = { clip -> viewModel.removeClip(clip.id) },
        )
        binding.recyclerView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.recyclerView.adapter = adapter

        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
        ) {
            // 长按拖动排序
            override fun isLongPressDragEnabled() = true

            override fun onMove(
                rv: RecyclerView,
                vh: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                adapter.onItemMove(vh.bindingAdapterPosition, target.bindingAdapterPosition)
                return true
            }

            override fun onSelectedChanged(
                viewHolder: RecyclerView.ViewHolder?,
                actionState: Int,
            ) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) dragging = true
            }

            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                dragging = false
                // 把拖拽后的最终顺序同步回 ViewModel（会触发播放列表重建）
                viewModel.reorder(adapter.currentItems().map { it.id })
            }

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) = Unit
        }
        itemTouchHelper = ItemTouchHelper(callback)
        itemTouchHelper.attachToRecyclerView(binding.recyclerView)
    }

    private fun setupButtons() {
        binding.toolbar.inflateMenu(R.menu.main_menu)
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_clear) {
                confirmClearAll()
                true
            } else false
        }
        binding.importButton.setOnClickListener {
            pickVideos.launch(arrayOf("video/*"))
        }
        binding.mergeButton.setOnClickListener {
            requestMergeWithStorage()
        }
        binding.cancelButton.setOnClickListener {
            viewModel.cancelMerge()
        }
    }

    // ---------- 导出到「存储卡0/1」的权限处理 ----------

    private fun requestMergeWithStorage() {
        if (viewModel.clips.value.size < 2) {
            Toast.makeText(this, "请至少导入 2 个视频片段", Toast.LENGTH_SHORT).show()
            return
        }
        if (hasStorageAccess()) startMergeToTarget() else requestStorageAccess()
    }

    private fun hasStorageAccess(): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
            Environment.isExternalStorageManager()

        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED

        else -> true
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            AlertDialog.Builder(this)
                .setTitle("需要存储权限")
                .setMessage("导出到「存储卡0/$OUTPUT_FOLDER」需要「所有文件访问」权限，请在接下来的设置页开启后返回。")
                .setPositiveButton("去设置") { _, _ ->
                    val appSettings = Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    runCatching { manageAllFilesLauncher.launch(appSettings) }
                        .onFailure {
                            manageAllFilesLauncher.launch(
                                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            )
                        }
                }
                .setNegativeButton("取消", null)
                .show()
        } else {
            requestWritePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    private fun onStoragePermissionDenied() {
        Toast.makeText(this, "未授予存储权限，无法导出到「存储卡0/$OUTPUT_FOLDER」", Toast.LENGTH_LONG).show()
    }

    /** 目标导出目录：内部存储根目录下的 OUTPUT_FOLDER，即 /存储卡0/1 。 */
    private fun targetOutputDir(): File =
        File(Environment.getExternalStorageDirectory(), OUTPUT_FOLDER)

    private fun startMergeToTarget() {
        viewModel.startMerge(targetOutputDir())
    }

    private fun confirmClearAll() {
        if (viewModel.clips.value.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("清空列表")
            .setMessage("确定移除全部已导入的视频片段？")
            .setPositiveButton("清空") { _, _ -> viewModel.clearAll() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.clips.collect { list ->
                        if (!dragging) {
                            adapter.submitList(list)
                            updatePlaylist(list)
                        }
                        binding.playerHint.visibility =
                            if (list.isEmpty()) View.VISIBLE else View.GONE
                        binding.mergeButton.isEnabled = list.size >= 2
                    }
                }
                launch {
                    viewModel.mergeState.collect { state -> renderMergeState(state) }
                }
            }
        }
    }

    /** 按当前片段顺序重建播放器播放列表；顺序未变时不打断正在进行的播放。 */
    private fun updatePlaylist(clips: List<VideoClip>) {
        val newUris = clips.map { it.uri }
        if (newUris == currentPlaylistUris) return
        currentPlaylistUris = newUris

        val exo = player ?: return
        if (newUris.isEmpty()) {
            exo.clearMediaItems()
            return
        }
        exo.setMediaItems(clips.map { MediaItem.fromUri(it.uri) })
        exo.prepare()
        exo.playWhenReady = false // 重排后默认不自动播放，等待用户点击
    }

    /** 点击某片段：从该片段开头开始连续预览。 */
    private fun seekToClip(position: Int) {
        val exo = player ?: return
        if (position < 0 || position >= exo.mediaItemCount) return
        exo.seekTo(position, 0)
        exo.playWhenReady = true
    }

    private fun renderMergeState(state: MergeState) {
        when (state) {
            is MergeState.Idle -> {
                binding.progressOverlay.visibility = View.GONE
            }

            is MergeState.Running -> {
                binding.progressOverlay.visibility = View.VISIBLE
                if (state.progress in 0..100) {
                    binding.progressBar.isIndeterminate = false
                    binding.progressBar.progress = state.progress
                    binding.progressText.text = "正在合并… ${state.progress}%"
                } else {
                    binding.progressBar.isIndeterminate = true
                    binding.progressText.text = "正在合并…"
                }
            }

            is MergeState.Success -> {
                binding.progressOverlay.visibility = View.GONE
                onMergeSuccess(state.file)
                viewModel.consumeMergeResult()
            }

            is MergeState.Error -> {
                binding.progressOverlay.visibility = View.GONE
                Toast.makeText(this, state.message, Toast.LENGTH_LONG).show()
                viewModel.consumeMergeResult()
            }
        }
    }

    private fun onMergeSuccess(file: File) {
        // 通知媒体库扫描，成片才能立即在文件管理器/相册中出现
        MediaScannerConnection.scanFile(
            this, arrayOf(file.absolutePath), arrayOf("video/mp4"), null
        )
        // 直接在顶部播放器里播放合并后的成片
        playResult(file)
        AlertDialog.Builder(this)
            .setTitle("合并完成")
            .setMessage("已保存到：\n${file.absolutePath}")
            .setPositiveButton("分享") { _, _ -> shareFile(file) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun playResult(file: File) {
        val exo = player ?: return
        val uri = contentUriFor(file)
        currentPlaylistUris = listOf(uri) // 阻止列表流把播放器再切回片段序列
        exo.setMediaItem(MediaItem.fromUri(uri))
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun contentUriFor(file: File): Uri =
        FileProvider.getUriForFile(this, "$packageName.fileprovider", file)

    private fun shareFile(file: File) {
        val uri = contentUriFor(file)
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(share, "分享视频"))
    }

    companion object {
        /** 导出目录名：内部存储根目录下的 "1"（/存储卡0/1）。 */
        private const val OUTPUT_FOLDER = "1"
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
        player = null
    }
}
