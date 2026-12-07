package com.claudefinances.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.claudefinances.app.R

/**
 * A bottom sheet in the launcher's style: card surface, thin border, a handle,
 * a serif title, plain rows and a clay button for the one key action.
 */
class Sheet(private val act: Activity, title: String? = null) {

    private val dialog = Dialog(act)
    private val d = act.resources.displayMetrics.density
    private val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private var actions: LinearLayout? = null

    private fun dp(v: Int) = (v * d).toInt()
    private fun colour(id: Int) = ContextCompat.getColor(act, id)

    init {
        if (title != null) {
            list.addView(TextView(act).apply {
                text = title
                tag = "serif"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTextColor(colour(R.color.text_primary))
                setPadding(dp(8), 0, dp(8), dp(12))
            })
        }
    }

    fun message(text: CharSequence): Sheet {
        list.addView(TextView(act).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(colour(R.color.text_secondary))
            setLineSpacing(0f, 1.25f)
            setPadding(dp(8), 0, dp(8), dp(16))
            setTextIsSelectable(true)
        })
        return this
    }

    fun row(label: String, detail: String? = null, selected: Boolean = false, onClick: () -> Unit): Sheet {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_row)
            setPadding(dp(8), dp(14), dp(8), dp(14))
            isClickable = true
            setOnClickListener { dialog.dismiss(); onClick() }
        }
        row.addView(TextView(act).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(colour(if (selected) R.color.claude_orange else R.color.text_primary))
        })
        if (detail != null) row.addView(TextView(act).apply {
            text = detail
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(colour(R.color.text_muted))
            setPadding(0, dp(2), 0, 0)
        })
        list.addView(row)
        return this
    }

    fun field(hint: String, value: String? = null, numeric: Boolean = false): EditText {
        val e = EditText(act).apply {
            this.hint = hint
            setText(value.orEmpty())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(colour(R.color.text_primary))
            setHintTextColor(colour(R.color.text_hint))
            setBackgroundResource(R.drawable.bg_field)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, 0, 0, dp(10))
        list.addView(e, lp)
        return e
    }

    fun view(v: View): Sheet {
        list.addView(v)
        return this
    }

    /** One clay button for the key action and a quiet text button beside it. */
    fun buttons(primary: String, onPrimary: () -> Boolean, secondary: String? = "Cancel", onSecondary: (() -> Unit)? = null): Sheet {
        val bar = actions ?: LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }.also { actions = it }
        bar.removeAllViews()
        if (secondary != null) bar.addView(button(secondary, false) { dialog.dismiss(); onSecondary?.invoke() })
        bar.addView(button(primary, true) { if (onPrimary()) dialog.dismiss() })
        return this
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit) = TextView(act).apply {
        text = label
        tag = "control"
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        minHeight = dp(44)
        setPadding(dp(20), 0, dp(20), 0)
        if (primary) {
            setTextColor(colour(R.color.on_clay))
            setBackgroundResource(R.drawable.bg_button_clay)
        } else {
            setTextColor(colour(R.color.text_secondary))
            setBackgroundResource(R.drawable.bg_row)
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.marginStart = dp(8)
        layoutParams = lp
        setOnClickListener { onClick() }
    }

    fun show(): Dialog {
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_sheet)
            setPadding(dp(16), dp(30), dp(16), dp(20))
        }
        val scroll = ScrollView(act).apply { isFillViewport = true; addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        actions?.let { root.addView(it) }
        Type.apply(root)

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setWindowAnimations(R.style.SheetMotion)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.6f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
        return dialog
    }
}
