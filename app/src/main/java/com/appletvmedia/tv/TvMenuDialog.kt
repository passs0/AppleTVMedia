package com.appletvmedia.tv

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

object TvMenuDialog {

    fun showOptions(
        context: Context,
        title: String,
        items: List<String>,
        onSelect: (Int) -> Unit
    ): Dialog {
        val typography = Typography(context)
        val dp = context.resources.displayMetrics.density
        val dialog = createBaseDialog(context)

        val card = buildCard(context, dp)
        val tvTitle = TextView(context).apply {
            text = title
            typeface = typography.displaySemibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.WHITE)
            setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), (14 * dp).toInt())
        }
        card.addView(tvTitle)

        val listCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        var firstRow: View? = null
        items.forEachIndexed { index, label ->
            val row = buildPillRow(context, dp, typography, label) {
                dialog.dismiss()
                onSelect(index)
            }
            if (index == 0) firstRow = row
            listCol.addView(row)
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(listCol)
        }
        val maxH = (context.resources.displayMetrics.heightPixels * 0.62f).toInt()
        card.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (items.size > 7) height = maxH
        })

        dialog.setContentView(card)
        dialog.window?.setLayout((420 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
        firstRow?.post { firstRow?.requestFocus() }
        return dialog
    }

    fun showMessage(
        context: Context,
        title: String,
        message: String,
        buttonText: String? = "Close"
    ): Dialog {
        val typography = Typography(context)
        val dp = context.resources.displayMetrics.density
        val dialog = createBaseDialog(context)

        val card = buildCard(context, dp)
        val tvTitle = TextView(context).apply {
            text = title
            typeface = typography.displaySemibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.WHITE)
            setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), (8 * dp).toInt())
        }
        val tvMsg = TextView(context).apply {
            text = message
            typeface = typography.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.parseColor("#CCFFFFFF"))
            setLineSpacing(0f, 1.2f)
            setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), (18 * dp).toInt())
        }
        card.addView(tvTitle)
        card.addView(tvMsg)

        if (!buttonText.isNullOrEmpty()) {
            val btn = buildPillRow(context, dp, typography, buttonText) { dialog.dismiss() }
            btn.gravity = Gravity.CENTER
            card.addView(btn)
            dialog.setContentView(card)
            dialog.window?.setLayout((400 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            dialog.show()
            btn.post { btn.requestFocus() }
        } else {
            dialog.setContentView(card)
            dialog.window?.setLayout((400 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            dialog.show()
        }
        return dialog
    }

    private fun createBaseDialog(context: Context): Dialog {
        return Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setDimAmount(0.55f)
            setOnKeyListener { d, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    d.dismiss()
                    true
                } else false
            }
        }
    }

    private fun buildCard(context: Context, dp: Float): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (22 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 24f * dp
                setColor(Color.parseColor("#EB16181E"))
                setStroke((1 * dp).toInt().coerceAtLeast(1), Color.parseColor("#38FFFFFF"))
            }
        }
    }

    private fun buildPillRow(
        context: Context,
        dp: Float,
        typography: Typography,
        label: String,
        onClick: () -> Unit
    ): TextView {
        return TextView(context).apply {
            text = label
            typeface = typography.medium
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.parseColor("#EBEBF5"))
            isFocusable = true
            isClickable = true
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * dp
                setColor(Color.TRANSPARENT)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4 * dp).toInt()
            }
            setOnFocusChangeListener { v, hasFocus ->
                (v.background as? GradientDrawable)?.setColor(
                    if (hasFocus) Color.WHITE else Color.TRANSPARENT
                )
                setTextColor(if (hasFocus) Color.BLACK else Color.parseColor("#EBEBF5"))
                typeface = if (hasFocus) typography.semibold else typography.medium
            }
            setOnClickListener { onClick() }
        }
    }
}
