package com.booknext.app.ai

import com.booknext.app.data.repository.BookRepository
import com.booknext.app.data.repository.KnowledgeBookContentLoader
import com.booknext.app.data.repository.KnowledgePassageSearchService
import com.booknext.app.data.repository.KnowledgeReadRepository
import com.booknext.app.data.repository.KnowledgeSearchService
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 只供显式诊断测试读取真实 API 配置和书籍正文；不提供写数据库能力。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface KnowledgeEvaluationEntryPoint {
    fun settings(): AiSettings
    fun engine(): AiEngine
    fun books(): BookRepository
    fun content(): KnowledgeBookContentLoader
    fun buildStates(): KnowledgeBuildStateDao
    fun knowledgeRead(): KnowledgeReadRepository
    fun knowledgeSearch(): KnowledgeSearchService
    fun knowledgePassages(): KnowledgePassageSearchService
}
