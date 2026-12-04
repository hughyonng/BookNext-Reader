package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

/** B1 新增：书籍量级分档的边界测试，三档区间全靠这几个边界值卡住，不能靠感觉判断对不对。 */
class BookScaleTest {

    @Test
    fun boundariesMatchPlanDocument() {
        assertEquals(BookScale.REGULAR, BookScale.of(0))
        assertEquals(BookScale.REGULAR, BookScale.of(1))
        assertEquals(BookScale.REGULAR, BookScale.of(20))
        assertEquals(BookScale.REGULAR, BookScale.of(50))
        assertEquals(BookScale.MEDIUM, BookScale.of(51))
        assertEquals(BookScale.MEDIUM, BookScale.of(117))
        assertEquals(BookScale.MEDIUM, BookScale.of(300))
        assertEquals(BookScale.EPIC, BookScale.of(301))
        assertEquals(BookScale.EPIC, BookScale.of(2004))
    }
}
