package com.appletvmedia.tv

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle

/**
 * Provides SF Pro primary typefaces with PingFangTC fallbacks for Chinese text.
 */
class Typography(context: Context) {

    val regular: Typeface
    val medium: Typeface
    val semibold: Typeface
    val displaySemibold: Typeface
    val displayBold: Typeface

    init {
        val res = context.resources

        val sfTextRegular = FontFamily.Builder(
            Font.Builder(res, R.font.sf_pro_text_regular)
                .setWeight(FontStyle.FONT_WEIGHT_NORMAL)
                .build()
        ).build()

        val sfTextMedium = FontFamily.Builder(
            Font.Builder(res, R.font.sf_pro_text_medium)
                .setWeight(FontStyle.FONT_WEIGHT_MEDIUM)
                .build()
        ).build()

        val sfTextSemibold = FontFamily.Builder(
            Font.Builder(res, R.font.sf_pro_text_semibold)
                .setWeight(FontStyle.FONT_WEIGHT_SEMI_BOLD)
                .build()
        ).build()

        val sfDisplaySemibold = FontFamily.Builder(
            Font.Builder(res, R.font.sf_pro_display_semibold)
                .setWeight(FontStyle.FONT_WEIGHT_SEMI_BOLD)
                .build()
        ).build()

        val sfDisplayBold = FontFamily.Builder(
            Font.Builder(res, R.font.sf_pro_display_bold)
                .setWeight(FontStyle.FONT_WEIGHT_BOLD)
                .build()
        ).build()

        val pingFangRegular = FontFamily.Builder(
            Font.Builder(res, R.font.pingfang_tc_regular)
                .setWeight(FontStyle.FONT_WEIGHT_NORMAL)
                .build()
        ).build()

        val pingFangSemibold = FontFamily.Builder(
            Font.Builder(res, R.font.pingfang_tc_semibold)
                .setWeight(FontStyle.FONT_WEIGHT_SEMI_BOLD)
                .build()
        ).build()

        regular = Typeface.CustomFallbackBuilder(sfTextRegular)
            .addCustomFallback(pingFangRegular)
            .setSystemFallback("sans-serif")
            .build()

        medium = Typeface.CustomFallbackBuilder(sfTextMedium)
            .addCustomFallback(pingFangRegular)
            .setSystemFallback("sans-serif")
            .build()

        semibold = Typeface.CustomFallbackBuilder(sfTextSemibold)
            .addCustomFallback(pingFangSemibold)
            .setSystemFallback("sans-serif")
            .build()

        displaySemibold = Typeface.CustomFallbackBuilder(sfDisplaySemibold)
            .addCustomFallback(pingFangSemibold)
            .setSystemFallback("sans-serif")
            .build()

        displayBold = Typeface.CustomFallbackBuilder(sfDisplayBold)
            .addCustomFallback(pingFangSemibold)
            .setSystemFallback("sans-serif")
            .build()
    }
}
