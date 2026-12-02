package com.booknext.app.ai

import com.booknext.app.offline.TrEngine
import org.junit.Assert.assertEquals
import org.junit.Test

/** A7 第①项：预热该预热谁的纯逻辑 */
class WarmupPlannerTest {
    @Test fun explainOrBookLocalWinsFirst() {
        assertEquals(
            WarmupTarget.LOCAL_AI,
            WarmupPlanner.plan(AiSource.LOCAL, AiSource.CLOUD, TrEngine.HUNYUAN, TrEngine.GENERAL),
        )
        assertEquals(
            WarmupTarget.LOCAL_AI,
            WarmupPlanner.plan(AiSource.CLOUD, AiSource.LOCAL, TrEngine.GENERAL, TrEngine.GENERAL),
        )
        // 解读和 AI 读书都选离线也只预热一次本机模型，不是两次
        assertEquals(
            WarmupTarget.LOCAL_AI,
            WarmupPlanner.plan(AiSource.LOCAL, AiSource.LOCAL, TrEngine.GENERAL, TrEngine.GENERAL),
        )
    }

    @Test fun hunyuanWhenNoLocalButTranslationUsesIt() {
        assertEquals(
            WarmupTarget.HUNYUAN,
            WarmupPlanner.plan(AiSource.CLOUD, AiSource.CLOUD, TrEngine.HUNYUAN, TrEngine.GENERAL),
        )
        assertEquals(
            WarmupTarget.HUNYUAN,
            WarmupPlanner.plan(AiSource.CLOUD, AiSource.CLOUD, TrEngine.GENERAL, TrEngine.HUNYUAN),
        )
    }

    @Test fun noneWhenEverythingIsCloudOrGeneral() {
        assertEquals(
            WarmupTarget.NONE,
            WarmupPlanner.plan(AiSource.CLOUD, AiSource.CLOUD, TrEngine.CLOUD, TrEngine.GENERAL),
        )
        assertEquals(
            WarmupTarget.NONE,
            WarmupPlanner.plan(AiSource.CLOUD, AiSource.CLOUD, TrEngine.GENERAL, TrEngine.GENERAL),
        )
    }

    @Test fun localTakesPriorityOverHunyuanWhenBothSelected() {
        // 解读选离线、同时翻译选混元：本机模型是全局唯一的，这一轮只能预热一个，离线 AI 优先
        assertEquals(
            WarmupTarget.LOCAL_AI,
            WarmupPlanner.plan(AiSource.LOCAL, AiSource.CLOUD, TrEngine.HUNYUAN, TrEngine.GENERAL),
        )
    }
}
