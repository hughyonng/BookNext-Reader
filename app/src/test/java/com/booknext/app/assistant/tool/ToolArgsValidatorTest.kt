package com.booknext.app.assistant.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolArgsValidatorTest {
    private val specs = listOf(
        ToolParameterSpec("bookId", ToolValueType.STRING, required = true),
        ToolParameterSpec("limit", ToolValueType.INTEGER),
        ToolParameterSpec("filter", ToolValueType.ENUM, enumValues = listOf("all", "favorite")),
    )

    @Test
    fun acceptsKnownFieldsAndCoercesInteger() {
        val result = ToolArgsValidator.validate(
            mapOf("bookId" to "b1", "limit" to 3.0, "filter" to "favorite"),
            specs,
        )

        assertTrue(result is ToolArgsValidation.Valid)
        assertEquals(3L, (result as ToolArgsValidation.Valid).values["limit"])
    }

    @Test
    fun rejectsUnknownField() {
        val result = ToolArgsValidator.validate(
            mapOf("bookId" to "b1", "path" to "/tmp/a"),
            specs,
        )

        assertTrue(result is ToolArgsValidation.Invalid)
    }

    @Test
    fun rejectsInvalidEnum() {
        val result = ToolArgsValidator.validate(
            mapOf("bookId" to "b1", "filter" to "deleted"),
            specs,
        )

        assertTrue(result is ToolArgsValidation.Invalid)
    }
}
