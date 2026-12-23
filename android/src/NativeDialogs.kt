package com.vysp3r.anthology

import android.app.Activity
import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView

/** Shared app-owned dialogs. Android permission and installer UI remain system-owned. */
object NativeDialogs {
    /** Context-free palette from the active native theme; never retains an Activity. */
    data class Appearance(val dark: Boolean, val background: Int, val foreground: Int, val accent: Int, val reducedMotion: Boolean = false,
        val surface: Int = background, val outline: Int = accent, val onAccent: Int = background, val textScale: Float = 1f, val canvas: Int = background)
    @Volatile var appearance: Appearance? = null
    fun currentAppearance(base: android.content.Context): Appearance {
        val dark = base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return appearance?.takeIf { it.dark == dark } ?: Appearance(
            dark, base.getColor(R.color.glasshaven_startup_background),
            base.getColor(R.color.glasshaven_startup_text), base.getColor(R.color.glasshaven_browser_accent))
    }
    @JvmStatic
    fun themedContext(base: android.content.Context): ContextThemeWrapper {
        val dark = currentAppearance(base).dark
        return ContextThemeWrapper(base,if(dark) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert).apply {
            applyOverrideConfiguration(Configuration(base.resources.configuration).apply {
                uiMode=(uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    (if(dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            })
            theme.applyStyle(R.style.Glasshaven_WebDialog,true)
        }
    }
    @JvmStatic
    fun dialog(activity: Activity): AlertDialog.Builder {
        val palette = currentAppearance(activity)
        val context = themedContext(activity)
        val television = activity.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
        return object : AlertDialog.Builder(context) {
            override fun create(): AlertDialog {
                val dialog = super.create()
                // Separate dialog windows must inherit private/credential screen protection.
                val secure = android.view.WindowManager.LayoutParams.FLAG_SECURE
                if (activity.window.attributes.flags and secure != 0) dialog.window?.addFlags(secure)
                val opener = activity.currentFocus
                // Do not consume OnShow: security prompts use it to install consent handlers.
                dialog.window?.decorView?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewDetachedFromWindow(view: View) {
                        opener?.post {
                            if (!activity.isDestroyed && activity.hasWindowFocus() && opener.isAttachedToWindow && opener.isShown)
                                opener.requestFocus()
                        }
                    }
                    override fun onViewAttachedToWindow(view: View) {
                        view.post {
                            if (!dialog.isShowing) return@post
                            dialog.window?.apply {
                                if(palette.reducedMotion)setWindowAnimations(0)
                                setBackgroundDrawable(InsetDrawable(GradientDrawable().apply {
                                    cornerRadius = dp(24).toFloat()
                                    setColor(palette.background)
                                }, dp(12)))
                                setLayout(minOf(activity.resources.displayMetrics.widthPixels, dp(560)), ViewGroup.LayoutParams.WRAP_CONTENT)
                                setDimAmount(0.4f)
                            }
                            // Platform dialogs follow the active app palette without overriding
                            // WebView preferred color scheme or third-party website content.
                            fun applyText(view: View) {
                                if (view is TextView) {
                                    view.setTextColor(android.content.res.ColorStateList(
                                        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                                        intArrayOf((palette.foreground and 0x00ffffff) or 0x61000000, palette.foreground)))
                                    view.setHintTextColor((palette.foreground and 0x00ffffff) or 0xb3000000.toInt())
                                }
                                if (view is ViewGroup) for (index in 0 until view.childCount) applyText(view.getChildAt(index))
                            }
                            applyText(dialog.window!!.decorView)
                            dialog.findViewById<TextView>(android.R.id.message)?.apply {
                                textSize = if (television) 18f else 16f
                                setLineSpacing(dp(3).toFloat(), 1f)
                            }
                            dialog.listView?.apply { divider = null; dividerHeight = 0 }
                            val buttons = listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)
                                .mapNotNull { dialog.getButton(it) }.filter { it.visibility == View.VISIBLE }
                            val available = minOf(activity.resources.displayMetrics.widthPixels, dp(560)) - dp(72)
                            val stacked = activity.resources.configuration.screenWidthDp <= 320 ||
                                buttons.sumOf { (it.paint.measureText(it.text.toString()) + dp(48)).toInt() } > available
                            for (button in buttons) {
                                button.apply {
                                    isAllCaps = false
                                    val accent = palette.accent
                                    setTextColor(android.content.res.ColorStateList(
                                        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                                        intArrayOf((accent and 0x00ffffff) or 0x61000000, accent)))
                                    minimumHeight = dp(if (television) 56 else 48)
                                    if (television) textSize = 18f
                                    isSingleLine = false
                                    maxLines = 3
                                    ellipsize = null
                                }
                            }
                            if (stacked && buttons.isNotEmpty()) {
                                fun contains(group: ViewGroup, child: View): Boolean {
                                    var node: android.view.ViewParent? = child.parent
                                    while (node != null) { if (node === group) return true; node = node.parent }
                                    return false
                                }
                                var group = buttons.first().parent as ViewGroup
                                while (buttons.any { !contains(group, it) }) group = group.parent as ViewGroup
                                // Framework versions nest neutral and confirmation actions differently.
                                // Flatten their common container, retaining the actual buttons/listeners.
                                if (group is LinearLayout) {
                                    val host = group.parent as ViewGroup
                                    val index = host.indexOfChild(group)
                                    val params = group.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
                                    val column = LinearLayout(context).apply {
                                        id = group.id
                                        orientation = LinearLayout.VERTICAL
                                        gravity = android.view.Gravity.TOP
                                        setPadding(group.paddingLeft, group.paddingTop, group.paddingRight, group.paddingBottom)
                                    }
                                    buttons.forEach { (it.parent as ViewGroup).removeView(it) }
                                    // Replace ButtonBarLayout: its onMeasure overrides manual orientation.
                                    host.removeView(group)
                                    host.addView(column, index, params)
                                    buttons.forEach { column.addView(it, LinearLayout.LayoutParams(-1, -2)) }
                                    val actionHeight = buttons.sumOf {
                                        it.measure(View.MeasureSpec.makeMeasureSpec(available.coerceAtLeast(dp(48)), View.MeasureSpec.EXACTLY),
                                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                                        it.measuredHeight
                                    } + column.paddingTop + column.paddingBottom
                                    val maximumActions = (activity.resources.displayMetrics.heightPixels - dp(160)).coerceAtLeast(dp(48))
                                    if (actionHeight > maximumActions) {
                                        // Tiny keypad displays cannot show three 48dp actions at once.
                                        // Preserve their real handlers and focus order inside a scroll area.
                                        host.removeView(column)
                                        val scroll = ScrollView(context).apply {
                                            isFillViewport = true
                                            addView(column, ViewGroup.LayoutParams(-1, -2))
                                        }
                                        params.height = maximumActions
                                        host.addView(scroll, index, params)
                                    } else {
                                        column.minimumHeight = actionHeight
                                        host.minimumHeight = actionHeight
                                    }
                                }
                            }
                        }
                    }
                })
                return dialog
            }
        }
    }
}
