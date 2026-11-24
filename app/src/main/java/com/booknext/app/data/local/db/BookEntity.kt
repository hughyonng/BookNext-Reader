package com.booknext.app.data.local.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "books")
data class BookEntity(
    @PrimaryKey val bookId: String,
    val title: String,
    val author: String,
    val format: String,           // epub / pdf / txt
    val coverPath: String? = null,
    val filePath: String? = null, // 本地文件路径（App 私有目录 files/local_books/）
    val fileSize: Long = 0L,
    val uploadTime: Long = 0L,
    val category: String = "",
    val isDownloaded: Boolean = false,
    val lastSyncTime: Long = 0L,
    val progress: String = "",    // Locator JSON 或 "page=N"
    val readingPercent: Float = 0f,
    val lastReadTime: Long = 0L,
    val isFinished: Boolean = false,
    val isFavorite: Boolean = false,
    val pendingSync: Boolean = false,
    val hasCover: Boolean = false,
    val status: String = "ready",
    val pageCount: Int? = null,
    val lastReadAt: Long = 0L,
    val totalReadingSeconds: Long = 0L,
    val readingSessionStart: Long = 0L,
    /** 文件内容的 SHA-256，用来判断是不是同一本书（v3 新增） */
    val sha256: String? = null,
    /** 封面主色（按书取色用，v4 新增；null = 还没算过，0 = 算过但取不到） */
    val coverColor: Int? = null,
)
