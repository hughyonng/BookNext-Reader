package com.booknext.app.data.local.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReaderPrefs @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private val FONT_SIZE = intPreferencesKey("font_size")
        private val FONT_FAMILY = stringPreferencesKey("font_family")
        private val LINE_SPACING = floatPreferencesKey("line_spacing")
        private val CUSTOM_FONT_PATH = stringPreferencesKey("custom_font_path")
        private val TEXT_COLOR = stringPreferencesKey("text_color")
        private val BG_COLOR = stringPreferencesKey("bg_color")
        private val BG_IMAGE_PATH = stringPreferencesKey("bg_image_path")
        private val BG_IMAGE_ALPHA = floatPreferencesKey("bg_image_alpha")
        private val FONT_BOLD = booleanPreferencesKey("font_bold")
        private val FONT_ITALIC = booleanPreferencesKey("font_italic")
        private val FONT_UNDERLINE = booleanPreferencesKey("font_underline")
        private val FONT_SHADOW = booleanPreferencesKey("font_shadow")
        private val TEXT_JUSTIFY = booleanPreferencesKey("text_justify")
        private val CHINESE_LAYOUT = booleanPreferencesKey("chinese_layout")
        private val VERTICAL_MODE = booleanPreferencesKey("vertical_mode")
        private val SIMPLIFIED_TRAD = stringPreferencesKey("simplified_trad")
        private val PARA_SPACING = floatPreferencesKey("para_spacing")
        private val CHAR_SPACING = floatPreferencesKey("char_spacing")
        private val FONT_SCALE = floatPreferencesKey("font_scale")
        private val PADDING_H = intPreferencesKey("padding_h")
        private val PADDING_TOP = intPreferencesKey("padding_top")
        private val PADDING_BOTTOM = intPreferencesKey("padding_bottom")
        private val PAGE_ANIMATION = stringPreferencesKey("page_animation")
        private val TAP_LEFT_ACTION = stringPreferencesKey("tap_left_action")
        private val TAP_RIGHT_ACTION = stringPreferencesKey("tap_right_action")
        private val TAP_CENTER_ACTION = stringPreferencesKey("tap_center_action")
        private val LONG_PRESS_ACTION = stringPreferencesKey("long_press_action")
        private val VOLUME_UP_ACTION = stringPreferencesKey("volume_up_action")
        private val VOLUME_DOWN_ACTION = stringPreferencesKey("volume_down_action")
        private val TAP_ZONE = stringPreferencesKey("tap_zone")
        private val NINE_ZONE_CONFIG = stringPreferencesKey("nine_zone_config")
        private val SWIPE_LEFT_ACTION = stringPreferencesKey("swipe_left_action")
        private val SWIPE_RIGHT_ACTION = stringPreferencesKey("swipe_right_action")
        private val SWIPE_UP_ACTION = stringPreferencesKey("swipe_up_action")
        private val SWIPE_DOWN_ACTION = stringPreferencesKey("swipe_down_action")
        private val SHOW_STATUS_BAR = booleanPreferencesKey("show_status_bar")
        private val SHOW_NAV_BAR = booleanPreferencesKey("show_nav_bar")
        private val SHOW_PROGRESS_BAR = booleanPreferencesKey("show_progress_bar")
        private val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        private val EDGE_SWIPE_FONT_SIZE = booleanPreferencesKey("edge_swipe_font_size")
        private val KEEP_LAST_LINE = booleanPreferencesKey("keep_last_line")
        private val SMART_INDENT = booleanPreferencesKey("smart_indent")
        private val REMOVE_EXTRA_BLANK = booleanPreferencesKey("remove_extra_blank")
        private val READING_REMINDER = booleanPreferencesKey("reading_reminder")
        private val READING_REMINDER_MINS = intPreferencesKey("reading_reminder_mins")
        private val TTS_SPLIT_MODE = stringPreferencesKey("tts_split_mode")
        private val TTS_RATE = floatPreferencesKey("tts_rate")
        private val TTS_PITCH = floatPreferencesKey("tts_pitch")
        private val TTS_VOLUME = floatPreferencesKey("tts_volume")
        private val ALLOW_TILT_FLIP = booleanPreferencesKey("allow_tilt_flip")
        private val ALLOW_PINCH_FONT = booleanPreferencesKey("allow_pinch_font")
        private val ALLOW_SWIPE_FLIP = booleanPreferencesKey("allow_swipe_flip")
        private val EPUB_USE_BOOK_FONT = booleanPreferencesKey("epub_use_book_font")
        private val EPUB_DISABLE_CSS = booleanPreferencesKey("epub_disable_css")
        private val EPUB_SHOW_ANNOTATIONS = booleanPreferencesKey("epub_show_annotations")
        private val SCREEN_ORIENTATION = stringPreferencesKey("screen_orientation")
        private val BRIGHTNESS = floatPreferencesKey("brightness")
        private val NAME_REPLACEMENTS = stringPreferencesKey("name_replacements")
        private val TRANSLATE_ENGINE = stringPreferencesKey("translate_engine")
        private val TRANSLATE_TARGET_LANG = stringPreferencesKey("translate_target_lang")
        private val VOCAB_HIGHLIGHT_ENABLED = booleanPreferencesKey("vocab_highlight_enabled")
        private val VOCAB_HIGHLIGHT_TIERS = stringPreferencesKey("vocab_highlight_tiers")
        // 分级显色：8 个等级各自一个颜色键（按您的反馈改成一一对应，不再按组合并）
        private val VOCAB_COLOR_KY = longPreferencesKey("vocab_color_ky")
        private val VOCAB_COLOR_GK = longPreferencesKey("vocab_color_gk")
        private val VOCAB_COLOR_CET4 = longPreferencesKey("vocab_color_cet4")
        private val VOCAB_COLOR_CET6 = longPreferencesKey("vocab_color_cet6")
        private val VOCAB_COLOR_TEM8 = longPreferencesKey("vocab_color_tem8")
        private val VOCAB_COLOR_IELTS = longPreferencesKey("vocab_color_ielts")
        private val VOCAB_COLOR_TOEFL = longPreferencesKey("vocab_color_toefl")
        private val VOCAB_COLOR_GRE = longPreferencesKey("vocab_color_gre")
    }

    // ── Reader Font / Visual ───────────────────────────
    val fontSize: Flow<Int> = context.dataStore.data.map { it[FONT_SIZE] ?: 17 }
    val fontFamily: Flow<String> = context.dataStore.data.map { it[FONT_FAMILY] ?: "serif" }
    val lineSpacing: Flow<Float> = context.dataStore.data.map { it[LINE_SPACING] ?: 1.8f }
    val customFontPath: Flow<String> = context.dataStore.data.map { it[CUSTOM_FONT_PATH] ?: "" }
    val textColor: Flow<String> = context.dataStore.data.map { it[TEXT_COLOR] ?: "" }
    val bgColor: Flow<String> = context.dataStore.data.map { it[BG_COLOR] ?: "" }
    val bgImagePath: Flow<String> = context.dataStore.data.map { it[BG_IMAGE_PATH] ?: "" }
    val bgImageAlpha: Flow<Float> = context.dataStore.data.map { it[BG_IMAGE_ALPHA] ?: 1.0f }
    val fontBold: Flow<Boolean> = context.dataStore.data.map { it[FONT_BOLD] ?: false }
    val fontItalic: Flow<Boolean> = context.dataStore.data.map { it[FONT_ITALIC] ?: false }
    val fontUnderline: Flow<Boolean> = context.dataStore.data.map { it[FONT_UNDERLINE] ?: false }
    val fontShadow: Flow<Boolean> = context.dataStore.data.map { it[FONT_SHADOW] ?: false }
    val textJustify: Flow<Boolean> = context.dataStore.data.map { it[TEXT_JUSTIFY] ?: true }
    val chineseLayout: Flow<Boolean> = context.dataStore.data.map { it[CHINESE_LAYOUT] ?: true }
    val verticalMode: Flow<Boolean> = context.dataStore.data.map { it[VERTICAL_MODE] ?: false }
    val simplifiedTrad: Flow<String> = context.dataStore.data.map { it[SIMPLIFIED_TRAD] ?: "none" }
    val paraSpacing: Flow<Float> = context.dataStore.data.map { it[PARA_SPACING] ?: 0.7f }
    val charSpacing: Flow<Float> = context.dataStore.data.map { it[CHAR_SPACING] ?: 0f }
    val fontScale: Flow<Float> = context.dataStore.data.map { it[FONT_SCALE] ?: 1.0f }
    val paddingH: Flow<Int> = context.dataStore.data.map { it[PADDING_H] ?: 20 }
    val paddingTop: Flow<Int> = context.dataStore.data.map { it[PADDING_TOP] ?: 16 }
    val paddingBottom: Flow<Int> = context.dataStore.data.map { it[PADDING_BOTTOM] ?: 16 }
    val pageAnimation: Flow<String> = context.dataStore.data.map { it[PAGE_ANIMATION] ?: "none" }

    // ── Reader Controls ────────────────────────────────
    val tapLeftAction: Flow<String> = context.dataStore.data.map { it[TAP_LEFT_ACTION] ?: "prev_page" }
    val tapRightAction: Flow<String> = context.dataStore.data.map { it[TAP_RIGHT_ACTION] ?: "next_page" }
    val tapCenterAction: Flow<String> = context.dataStore.data.map { it[TAP_CENTER_ACTION] ?: "toggle_ui" }
    val longPressAction: Flow<String> = context.dataStore.data.map { it[LONG_PRESS_ACTION] ?: "select_text" }
    val volumeUpAction: Flow<String> = context.dataStore.data.map { it[VOLUME_UP_ACTION] ?: "prev_page" }
    val volumeDownAction: Flow<String> = context.dataStore.data.map { it[VOLUME_DOWN_ACTION] ?: "next_page" }
    val tapZone: Flow<String> = context.dataStore.data.map { it[TAP_ZONE] ?: "three_zone" }
    val nineZoneConfig: Flow<String> = context.dataStore.data.map { it[NINE_ZONE_CONFIG] ?: "" }
    val swipeLeftAction: Flow<String> = context.dataStore.data.map { it[SWIPE_LEFT_ACTION] ?: "none" }
    val swipeRightAction: Flow<String> = context.dataStore.data.map { it[SWIPE_RIGHT_ACTION] ?: "none" }
    val swipeUpAction: Flow<String> = context.dataStore.data.map { it[SWIPE_UP_ACTION] ?: "none" }
    val swipeDownAction: Flow<String> = context.dataStore.data.map { it[SWIPE_DOWN_ACTION] ?: "none" }

    // ── Reader Other Options ───────────────────────────
    val showStatusBar: Flow<Boolean> = context.dataStore.data.map { it[SHOW_STATUS_BAR] ?: false }
    val showNavBar: Flow<Boolean> = context.dataStore.data.map { it[SHOW_NAV_BAR] ?: false }
    val showProgressBar: Flow<Boolean> = context.dataStore.data.map { it[SHOW_PROGRESS_BAR] ?: false }
    val keepScreenOn: Flow<Boolean> = context.dataStore.data.map { it[KEEP_SCREEN_ON] ?: true }
    val edgeSwipeFontSize: Flow<Boolean> = context.dataStore.data.map { it[EDGE_SWIPE_FONT_SIZE] ?: false }
    val keepLastLine: Flow<Boolean> = context.dataStore.data.map { it[KEEP_LAST_LINE] ?: false }
    val smartIndent: Flow<Boolean> = context.dataStore.data.map { it[SMART_INDENT] ?: true }
    val removeExtraBlank: Flow<Boolean> = context.dataStore.data.map { it[REMOVE_EXTRA_BLANK] ?: false }
    val readingReminder: Flow<Boolean> = context.dataStore.data.map { it[READING_REMINDER] ?: false }
    val readingReminderMins: Flow<Int> = context.dataStore.data.map { it[READING_REMINDER_MINS] ?: 30 }
    val ttsSplitMode: Flow<String> = context.dataStore.data.map { it[TTS_SPLIT_MODE] ?: "sentence" }
    val allowTiltFlip: Flow<Boolean> = context.dataStore.data.map { it[ALLOW_TILT_FLIP] ?: false }
    val allowPinchFont: Flow<Boolean> = context.dataStore.data.map { it[ALLOW_PINCH_FONT] ?: true }
    val allowSwipeFlip: Flow<Boolean> = context.dataStore.data.map { it[ALLOW_SWIPE_FLIP] ?: true }
    val epubUseBookFont: Flow<Boolean> = context.dataStore.data.map { it[EPUB_USE_BOOK_FONT] ?: true }
    val epubDisableCss: Flow<Boolean> = context.dataStore.data.map { it[EPUB_DISABLE_CSS] ?: false }
    val epubShowAnnotations: Flow<Boolean> = context.dataStore.data.map { it[EPUB_SHOW_ANNOTATIONS] ?: false }
    val screenOrientation: Flow<String> = context.dataStore.data.map { it[SCREEN_ORIENTATION] ?: "auto" }
    val brightness: Flow<Float> = context.dataStore.data.map { it[BRIGHTNESS] ?: -1f }
    val nameReplacements: Flow<String> = context.dataStore.data.map { it[NAME_REPLACEMENTS] ?: "" }
    val translateEngine: Flow<String> = context.dataStore.data.map { it[TRANSLATE_ENGINE] ?: "google" }
    val translateTargetLang: Flow<String> = context.dataStore.data.map { it[TRANSLATE_TARGET_LANG] ?: "zh-CN" }

    // ── TTS（系统朗读） ─────────────────────────────────
    val ttsRate: Flow<Float> = context.dataStore.data.map { it[TTS_RATE] ?: 1.0f }
    val ttsPitch: Flow<Float> = context.dataStore.data.map { it[TTS_PITCH] ?: 1.0f }
    val ttsVolume: Flow<Float> = context.dataStore.data.map { it[TTS_VOLUME] ?: 1.0f }

    // ── 分级显色（英文单词按四级/六级/专八/雅思/托福分级变色） ────────────────
    val vocabHighlightEnabled: Flow<Boolean> = context.dataStore.data.map { it[VOCAB_HIGHLIGHT_ENABLED] ?: false }
    /** 空格分隔的分级 key（对应 VocabTier.tag），没存过时默认全部等级都显示 */
    val vocabHighlightTiers: Flow<String> = context.dataStore.data.map { it[VOCAB_HIGHLIGHT_TIERS] ?: "" }

    // —— 分级显色：8 个等级各自一个颜色（ARGB Long），用户在"译文管理"里逐个换；默认值和
    // com.booknext.app.dictionary.VocabHighlighter.TIER_COLOR 里原有的 8 个区分色保持一致 ——
    private fun vocabColorKeyFor(tier: com.booknext.app.dictionary.VocabTier) = when (tier) {
        com.booknext.app.dictionary.VocabTier.KY -> VOCAB_COLOR_KY
        com.booknext.app.dictionary.VocabTier.GK -> VOCAB_COLOR_GK
        com.booknext.app.dictionary.VocabTier.CET4 -> VOCAB_COLOR_CET4
        com.booknext.app.dictionary.VocabTier.CET6 -> VOCAB_COLOR_CET6
        com.booknext.app.dictionary.VocabTier.TEM8 -> VOCAB_COLOR_TEM8
        com.booknext.app.dictionary.VocabTier.IELTS -> VOCAB_COLOR_IELTS
        com.booknext.app.dictionary.VocabTier.TOEFL -> VOCAB_COLOR_TOEFL
        com.booknext.app.dictionary.VocabTier.GRE -> VOCAB_COLOR_GRE
    }
    fun vocabColor(tier: com.booknext.app.dictionary.VocabTier): Flow<Long> = context.dataStore.data.map {
        it[vocabColorKeyFor(tier)] ?: com.booknext.app.dictionary.VocabHighlighter.TIER_COLOR[tier] ?: 0xFF000000L
    }

    // ── Write methods ──────────────────────────────────

    suspend fun saveFontSize(size: Int) { context.dataStore.edit { it[FONT_SIZE] = size } }
    suspend fun saveFontFamily(family: String) { context.dataStore.edit { it[FONT_FAMILY] = family } }
    suspend fun saveLineSpacing(spacing: Float) { context.dataStore.edit { it[LINE_SPACING] = spacing } }
    suspend fun saveCustomFontPath(path: String) { context.dataStore.edit { it[CUSTOM_FONT_PATH] = path } }
    suspend fun saveScreenOrientation(orientation: String) { context.dataStore.edit { it[SCREEN_ORIENTATION] = orientation } }
    suspend fun saveBrightness(value: Float) { context.dataStore.edit { it[BRIGHTNESS] = value } }
    suspend fun saveNameReplacements(json: String) { context.dataStore.edit { it[NAME_REPLACEMENTS] = json } }

    suspend fun saveTextColor(v: String) { context.dataStore.edit { it[TEXT_COLOR] = v } }
    suspend fun saveBgColor(v: String) { context.dataStore.edit { it[BG_COLOR] = v } }
    suspend fun saveBgImagePath(v: String) { context.dataStore.edit { it[BG_IMAGE_PATH] = v } }
    suspend fun saveBgImageAlpha(v: Float) { context.dataStore.edit { it[BG_IMAGE_ALPHA] = v } }
    suspend fun saveFontBold(v: Boolean) { context.dataStore.edit { it[FONT_BOLD] = v } }
    suspend fun saveFontItalic(v: Boolean) { context.dataStore.edit { it[FONT_ITALIC] = v } }
    suspend fun saveFontUnderline(v: Boolean) { context.dataStore.edit { it[FONT_UNDERLINE] = v } }
    suspend fun saveFontShadow(v: Boolean) { context.dataStore.edit { it[FONT_SHADOW] = v } }
    suspend fun saveTextJustify(v: Boolean) { context.dataStore.edit { it[TEXT_JUSTIFY] = v } }
    suspend fun saveChineseLayout(v: Boolean) { context.dataStore.edit { it[CHINESE_LAYOUT] = v } }
    suspend fun saveVerticalMode(v: Boolean) { context.dataStore.edit { it[VERTICAL_MODE] = v } }
    suspend fun saveSimplifiedTrad(v: String) { context.dataStore.edit { it[SIMPLIFIED_TRAD] = v } }
    suspend fun saveParaSpacing(v: Float) { context.dataStore.edit { it[PARA_SPACING] = v } }
    suspend fun saveCharSpacing(v: Float) { context.dataStore.edit { it[CHAR_SPACING] = v } }
    suspend fun saveFontScale(v: Float) { context.dataStore.edit { it[FONT_SCALE] = v } }
    suspend fun savePaddingH(v: Int) { context.dataStore.edit { it[PADDING_H] = v } }
    suspend fun savePaddingTop(v: Int) { context.dataStore.edit { it[PADDING_TOP] = v } }
    suspend fun savePaddingBottom(v: Int) { context.dataStore.edit { it[PADDING_BOTTOM] = v } }
    suspend fun savePageAnimation(v: String) { context.dataStore.edit { it[PAGE_ANIMATION] = v } }

    suspend fun saveTapLeftAction(v: String) { context.dataStore.edit { it[TAP_LEFT_ACTION] = v } }
    suspend fun saveTapRightAction(v: String) { context.dataStore.edit { it[TAP_RIGHT_ACTION] = v } }
    suspend fun saveTapCenterAction(v: String) { context.dataStore.edit { it[TAP_CENTER_ACTION] = v } }
    suspend fun saveLongPressAction(v: String) { context.dataStore.edit { it[LONG_PRESS_ACTION] = v } }
    suspend fun saveVolumeUpAction(v: String) { context.dataStore.edit { it[VOLUME_UP_ACTION] = v } }
    suspend fun saveVolumeDownAction(v: String) { context.dataStore.edit { it[VOLUME_DOWN_ACTION] = v } }
    suspend fun saveTapZone(v: String) { context.dataStore.edit { it[TAP_ZONE] = v } }
    suspend fun saveNineZoneConfig(v: String) { context.dataStore.edit { it[NINE_ZONE_CONFIG] = v } }
    suspend fun saveSwipeLeftAction(v: String) { context.dataStore.edit { it[SWIPE_LEFT_ACTION] = v } }
    suspend fun saveSwipeRightAction(v: String) { context.dataStore.edit { it[SWIPE_RIGHT_ACTION] = v } }
    suspend fun saveSwipeUpAction(v: String) { context.dataStore.edit { it[SWIPE_UP_ACTION] = v } }
    suspend fun saveSwipeDownAction(v: String) { context.dataStore.edit { it[SWIPE_DOWN_ACTION] = v } }

    suspend fun saveShowStatusBar(v: Boolean) { context.dataStore.edit { it[SHOW_STATUS_BAR] = v } }
    suspend fun saveShowNavBar(v: Boolean) { context.dataStore.edit { it[SHOW_NAV_BAR] = v } }
    suspend fun saveShowProgressBar(v: Boolean) { context.dataStore.edit { it[SHOW_PROGRESS_BAR] = v } }
    suspend fun saveKeepScreenOn(v: Boolean) { context.dataStore.edit { it[KEEP_SCREEN_ON] = v } }
    suspend fun saveEdgeSwipeFontSize(v: Boolean) { context.dataStore.edit { it[EDGE_SWIPE_FONT_SIZE] = v } }
    suspend fun saveKeepLastLine(v: Boolean) { context.dataStore.edit { it[KEEP_LAST_LINE] = v } }
    suspend fun saveSmartIndent(v: Boolean) { context.dataStore.edit { it[SMART_INDENT] = v } }
    suspend fun saveRemoveExtraBlank(v: Boolean) { context.dataStore.edit { it[REMOVE_EXTRA_BLANK] = v } }
    suspend fun saveReadingReminder(v: Boolean) { context.dataStore.edit { it[READING_REMINDER] = v } }
    suspend fun saveReadingReminderMins(v: Int) { context.dataStore.edit { it[READING_REMINDER_MINS] = v } }
    suspend fun saveTtsSplitMode(v: String) { context.dataStore.edit { it[TTS_SPLIT_MODE] = v } }
    suspend fun saveAllowTiltFlip(v: Boolean) { context.dataStore.edit { it[ALLOW_TILT_FLIP] = v } }
    suspend fun saveAllowPinchFont(v: Boolean) { context.dataStore.edit { it[ALLOW_PINCH_FONT] = v } }
    suspend fun saveAllowSwipeFlip(v: Boolean) { context.dataStore.edit { it[ALLOW_SWIPE_FLIP] = v } }
    suspend fun saveEpubUseBookFont(v: Boolean) { context.dataStore.edit { it[EPUB_USE_BOOK_FONT] = v } }
    suspend fun saveEpubDisableCss(v: Boolean) { context.dataStore.edit { it[EPUB_DISABLE_CSS] = v } }
    suspend fun saveEpubShowAnnotations(v: Boolean) { context.dataStore.edit { it[EPUB_SHOW_ANNOTATIONS] = v } }

    suspend fun saveTtsParams(rate: Float, pitch: Float, volume: Float) {
        context.dataStore.edit { it[TTS_RATE] = rate; it[TTS_PITCH] = pitch; it[TTS_VOLUME] = volume }
    }

    suspend fun saveTranslateEngine(v: String) { context.dataStore.edit { it[TRANSLATE_ENGINE] = v } }
    suspend fun saveTranslateTargetLang(v: String) { context.dataStore.edit { it[TRANSLATE_TARGET_LANG] = v } }

    suspend fun saveVocabHighlightEnabled(v: Boolean) { context.dataStore.edit { it[VOCAB_HIGHLIGHT_ENABLED] = v } }
    suspend fun saveVocabHighlightTiers(v: String) { context.dataStore.edit { it[VOCAB_HIGHLIGHT_TIERS] = v } }
    suspend fun saveVocabColor(tier: com.booknext.app.dictionary.VocabTier, v: Long) {
        context.dataStore.edit { it[vocabColorKeyFor(tier)] = v }
    }

    // ── Batch saves ────────────────────────────────────
    suspend fun saveVisualOptions(fontSize: Int, lineSpacing: Float, fontFamily: String) {
        context.dataStore.edit {
            it[FONT_SIZE] = fontSize; it[LINE_SPACING] = lineSpacing; it[FONT_FAMILY] = fontFamily
        }
    }

    suspend fun saveControlOptions(
        tapLeftAction: String, tapRightAction: String, tapCenterAction: String,
        longPressAction: String, volumeUpAction: String, volumeDownAction: String,
        tapZone: String, nineZoneConfig: String, swipeLeftAction: String,
        swipeRightAction: String, swipeUpAction: String, swipeDownAction: String,
    ) {
        context.dataStore.edit {
            it[TAP_LEFT_ACTION] = tapLeftAction; it[TAP_RIGHT_ACTION] = tapRightAction
            it[TAP_CENTER_ACTION] = tapCenterAction; it[LONG_PRESS_ACTION] = longPressAction
            it[VOLUME_UP_ACTION] = volumeUpAction; it[VOLUME_DOWN_ACTION] = volumeDownAction
            it[TAP_ZONE] = tapZone; it[NINE_ZONE_CONFIG] = nineZoneConfig
            it[SWIPE_LEFT_ACTION] = swipeLeftAction; it[SWIPE_RIGHT_ACTION] = swipeRightAction
            it[SWIPE_UP_ACTION] = swipeUpAction; it[SWIPE_DOWN_ACTION] = swipeDownAction
        }
    }

    suspend fun saveOtherOptions(
        showStatusBar: Boolean, showNavBar: Boolean, showProgressBar: Boolean, keepScreenOn: Boolean,
        edgeSwipeFontSize: Boolean, keepLastLine: Boolean, smartIndent: Boolean,
        removeExtraBlank: Boolean, blueLight: Boolean, blueLightAmount: Float,
        readingReminder: Boolean, readingReminderMins: Int, ttsSplitMode: String,
        allowTiltFlip: Boolean, allowPinchFont: Boolean, allowSwipeFlip: Boolean,
        epubUseBookFont: Boolean, epubDisableCss: Boolean, epubShowAnnotations: Boolean,
    ) {
        context.dataStore.edit {
            it[SHOW_STATUS_BAR] = showStatusBar; it[SHOW_NAV_BAR] = showNavBar; it[SHOW_PROGRESS_BAR] = showProgressBar; it[KEEP_SCREEN_ON] = keepScreenOn
            it[EDGE_SWIPE_FONT_SIZE] = edgeSwipeFontSize
            it[KEEP_LAST_LINE] = keepLastLine; it[SMART_INDENT] = smartIndent
            it[REMOVE_EXTRA_BLANK] = removeExtraBlank
            it[READING_REMINDER] = readingReminder; it[READING_REMINDER_MINS] = readingReminderMins; it[TTS_SPLIT_MODE] = ttsSplitMode
            it[ALLOW_TILT_FLIP] = allowTiltFlip; it[ALLOW_PINCH_FONT] = allowPinchFont
            it[ALLOW_SWIPE_FLIP] = allowSwipeFlip; it[EPUB_USE_BOOK_FONT] = epubUseBookFont
            it[EPUB_DISABLE_CSS] = epubDisableCss; it[EPUB_SHOW_ANNOTATIONS] = epubShowAnnotations
        }
    }

    suspend fun batch(block: suspend MutablePreferences.() -> Unit) {
        context.dataStore.edit { it.block() }
    }

    suspend fun clear() {
        context.dataStore.edit { it.clear() }
    }
}
