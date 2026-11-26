package com.booknext.app.offline

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import java.io.File

/**
 * 「自己下载模型」用的文件夹：`Download/BookNext/models/`（离线翻译和本机 AI 共用一个文件夹，按扩展名区分）。
 * - 第一次由用户在系统文件夹选择器里点一下授权（自动定位到这个文件夹），App 拿到长期读取权限后就能扫描；
 * - 授权记在 SharedPreferences「ai_assistant」的 `models.tree` 里；用户在系统里撤销权限后会提示重新授权；
 * - 读的是 content:// 地址，所以导入时复制到 App 私有目录再用（推理引擎要真实文件路径）。
 */
object ModelFolder {
    private const val PREFS = "ai_assistant"
    private const val KEY = "models.tree"
    private const val EXTERNAL = "com.android.externalstorage.documents"

    /** 系统文件夹选择器打开时定位到的位置（文件夹不存在时选择器会停在上一级） */
    fun initialUri(): Uri = DocumentsContract.buildDocumentUri(EXTERNAL, "primary:" + ModelImport.FOLDER)

    /** 尽量先把文件夹建好，方便用户用文件管理器直接放进去（建不了也没关系，说明页里有写怎么建） */
    fun ensureFolder() {
        runCatching {
            @Suppress("DEPRECATION")
            val root = Environment.getExternalStorageDirectory()
            File(root, ModelImport.FOLDER).mkdirs()
        }.onFailure { Log.i("BookNext", "建模型文件夹没成功（不影响使用）：${it.message}") }
    }

    /** 已授权的文件夹（权限还在才返回） */
    fun saved(ctx: Context): Uri? {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return null
        val uri = Uri.parse(s)
        val ok = ctx.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        return if (ok) uri else null
    }

    /** 记下用户选的文件夹，并申请长期读取权限 */
    fun save(ctx: Context, tree: Uri): Boolean = runCatching {
        ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tree.toString()).apply()
        true
    }.getOrElse { Log.w("BookNext", "模型文件夹授权失败", it); false }

    /** 给用户看的文件夹名字（例如「Download/BookNext/models」） */
    fun displayName(tree: Uri): String = runCatching {
        DocumentsContract.getTreeDocumentId(tree).substringAfter(':').ifBlank { "手机存储" }
    }.getOrDefault(tree.toString())

    /** 列出文件夹里的文件（含下一层子文件夹里的，方便用户整个下载目录放进去） */
    fun list(ctx: Context, tree: Uri): List<FoundFile> {
        val out = ArrayList<FoundFile>()
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        listInto(ctx, tree, rootId, out, depth = 0)
        return out
    }

    private fun listInto(ctx: Context, tree: Uri, docId: String, out: MutableList<FoundFile>, depth: Int) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        ctx.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val size = if (c.isNull(2)) -1L else c.getLong(2)
                val mime = c.getString(3).orEmpty()
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (depth < 1) listInto(ctx, tree, id, out, depth + 1)
                } else {
                    out.add(FoundFile(name, size, DocumentsContract.buildDocumentUriUsingTree(tree, id).toString()))
                }
            }
        }
    }

    /** 用「选择文件导入」选的一个文件：读名字和大小 */
    fun describe(ctx: Context, uri: Uri): FoundFile? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val name = c.getString(0) ?: uri.lastPathSegment ?: "模型文件"
            val size = if (c.isNull(1)) -1L else c.getLong(1)
            FoundFile(name, size, uri.toString())
        }
    }.getOrNull()
}
