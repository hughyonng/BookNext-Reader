package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.data.repository.BookRepository
import com.booknext.app.data.repository.KnowledgeBookContentLoader
import com.booknext.app.data.repository.KnowledgeExplicitAliasBackfill
import com.booknext.app.data.repository.KnowledgeP0Reconciler
import com.booknext.app.data.repository.KnowledgeStatusService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 仅供显式 P0 验收测试对真实书库执行幂等对账；普通启动和测试不会自动调用。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface KnowledgeP0EntryPoint {
    fun books(): BookRepository
    fun content(): KnowledgeBookContentLoader
    fun reconciler(): KnowledgeP0Reconciler
    fun explicitAliasBackfill(): KnowledgeExplicitAliasBackfill
    fun statusService(): KnowledgeStatusService
    fun buildStates(): KnowledgeBuildStateDao
    fun eventGraph(): KnowledgeEventGraphDao
}
