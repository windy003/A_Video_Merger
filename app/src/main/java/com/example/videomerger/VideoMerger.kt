package com.example.videomerger

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer

/**
 * 使用 Media3 [Transformer] 将多个视频片段按顺序拼接为一个 mp4。
 *
 * Transformer 需要在带 Looper 的线程（主线程）上创建与启动，
 * 回调也会在该线程上派发，因此本类只应从主线程调用。
 */
@OptIn(UnstableApi::class)
class VideoMerger(private val context: Context) {

    fun interface ProgressCallback {
        /** progress 取值 0..100，未知时为 -1。 */
        fun onProgress(progress: Int)
    }

    private var transformer: Transformer? = null

    /**
     * 开始合并。
     *
     * @param uris       按目标顺序排列的片段 Uri 列表
     * @param outputPath 输出文件的绝对路径（.mp4）
     */
    fun start(
        uris: List<Uri>,
        outputPath: String,
        onProgress: ProgressCallback,
        onSuccess: (ExportResult) -> Unit,
        onError: (ExportException) -> Unit,
    ) {
        val editedItems = uris.map { uri ->
            EditedMediaItem.Builder(MediaItem.fromUri(uri)).build()
        }
        val sequence = EditedMediaItemSequence(editedItems)
        val composition = Composition.Builder(sequence).build()

        val t = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) {
                    transformer = null
                    onSuccess(result)
                }

                override fun onError(
                    composition: Composition,
                    result: ExportResult,
                    exception: ExportException,
                ) {
                    transformer = null
                    onError(exception)
                }
            })
            .build()

        transformer = t
        t.start(composition, outputPath)

        // 轮询进度
        pollProgress(onProgress)
    }

    private val progressHolder = androidx.media3.transformer.ProgressHolder()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun pollProgress(onProgress: ProgressCallback) {
        val t = transformer ?: return
        val state = t.getProgress(progressHolder)
        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
            onProgress.onProgress(progressHolder.progress)
        } else if (state == Transformer.PROGRESS_STATE_UNAVAILABLE) {
            onProgress.onProgress(-1)
        }
        if (transformer != null) {
            mainHandler.postDelayed({ pollProgress(onProgress) }, 200)
        }
    }

    /** 取消进行中的合并。 */
    fun cancel() {
        transformer?.cancel()
        transformer = null
    }
}
