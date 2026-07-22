package com.example.videomerger

import android.net.Uri

/**
 * 一个待合并的视频片段。
 *
 * @param id       稳定的唯一 id（用于 RecyclerView diff / 拖拽）
 * @param uri      片段的内容 Uri
 * @param name     显示名称（文件名）
 * @param durationMs 时长，毫秒；-1 表示尚未读取到
 */
data class VideoClip(
    val id: Long,
    val uri: Uri,
    val name: String,
    val durationMs: Long = -1L,
)
