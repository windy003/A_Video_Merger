package com.example.videomerger

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** 合并任务的界面状态。 */
sealed interface MergeState {
    data object Idle : MergeState
    data class Running(val progress: Int) : MergeState   // progress: 0..100，-1 表示未知
    data class Success(val file: File) : MergeState
    data class Error(val message: String) : MergeState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val idGen = AtomicLong(1)
    private val merger = VideoMerger(app)

    private val _clips = MutableStateFlow<List<VideoClip>>(emptyList())
    val clips: StateFlow<List<VideoClip>> = _clips.asStateFlow()

    private val _mergeState = MutableStateFlow<MergeState>(MergeState.Idle)
    val mergeState: StateFlow<MergeState> = _mergeState.asStateFlow()

    /** 导入一批新选中的视频，追加到列表末尾。 */
    fun addClips(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val existing = _clips.value.map { it.uri }.toSet()
        val newClips = uris
            .filter { it !in existing }
            .map { uri ->
                VideoClip(
                    id = idGen.getAndIncrement(),
                    uri = uri,
                    name = queryDisplayName(uri),
                )
            }
        if (newClips.isEmpty()) return
        _clips.value = _clips.value + newClips
        newClips.forEach { loadDuration(it) }
    }

    fun removeClip(id: Long) {
        _clips.value = _clips.value.filterNot { it.id == id }
    }

    fun clearAll() {
        _clips.value = emptyList()
    }

    /** 拖拽排序：将 from 位置的元素移动到 to 位置。 */
    fun moveClip(from: Int, to: Int) {
        val list = _clips.value.toMutableList()
        if (from !in list.indices || to !in list.indices) return
        list.add(to, list.removeAt(from))
        _clips.value = list
    }

    /** 按给定 id 顺序重排（拖拽结束后同步最终顺序，保留各项最新的时长等信息）。 */
    fun reorder(orderedIds: List<Long>) {
        val map = _clips.value.associateBy { it.id }
        val reordered = orderedIds.mapNotNull { map[it] }
        if (reordered.size == _clips.value.size) {
            _clips.value = reordered
        }
    }

    private fun loadDuration(clip: VideoClip) {
        viewModelScope.launch(Dispatchers.IO) {
            val duration = runCatching {
                MediaMetadataRetriever().use { r ->
                    r.setDataSource(getApplication(), clip.uri)
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: -1L
                }
            }.getOrDefault(-1L)

            _clips.value = _clips.value.map {
                if (it.id == clip.id) it.copy(durationMs = duration) else it
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        val resolver = getApplication<Application>().contentResolver
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) return c.getString(idx)
                    }
                }
        }
        return uri.lastPathSegment ?: "视频"
    }

    /**
     * 开始合并。仅可在主线程调用。
     *
     * @param outputDir 输出目录（由界面层根据权限决定，通常是 /存储卡0/1）
     */
    fun startMerge(outputDir: File) {
        val current = _clips.value
        if (current.size < 2) {
            _mergeState.value = MergeState.Error("请至少导入 2 个视频片段")
            return
        }
        if (_mergeState.value is MergeState.Running) return

        val outDir = outputDir.apply { mkdirs() }
        if (!outDir.isDirectory) {
            _mergeState.value = MergeState.Error("无法创建导出目录：${outDir.absolutePath}")
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(outDir, "merged_$stamp.mp4")

        _mergeState.value = MergeState.Running(-1)
        merger.start(
            uris = current.map { it.uri },
            outputPath = outFile.absolutePath,
            onProgress = { p -> _mergeState.value = MergeState.Running(p) },
            onSuccess = { _mergeState.value = MergeState.Success(outFile) },
            onError = { e ->
                _mergeState.value = MergeState.Error(e.localizedMessage ?: "合并失败")
            },
        )
    }

    fun cancelMerge() {
        merger.cancel()
        _mergeState.value = MergeState.Idle
    }

    /** 把状态复位为 Idle（例如用户已处理完成/错误提示后）。 */
    fun consumeMergeResult() {
        if (_mergeState.value !is MergeState.Running) {
            _mergeState.value = MergeState.Idle
        }
    }

    override fun onCleared() {
        super.onCleared()
        merger.cancel()
    }
}
