package com.booknext.app.data.local.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "annotations")
data class AnnotationEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val locatorJson: String,
    /** highlight（背景高亮）/ underline（下划线）/ wavy（波浪线）；旧数据还有 note / quote，按背景高亮显示 */
    val type: String,
    val color: Int = 0xFFFFD700.toInt(),
    val note: String = "",
    val selectedText: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val syncedAt: Long = 0L,
    /** 想法的来源：空 = 自己写的；ai = AI 解读存下来的；translate = 译文（数据库 v5 新增） */
    val source: String = "",
)
