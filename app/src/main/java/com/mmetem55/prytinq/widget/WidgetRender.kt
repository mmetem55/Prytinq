package com.mmetem55.prytinq.widget

import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.util.SizeF
import android.view.View
import android.appwidget.AppWidgetManager
import android.widget.RemoteViews
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.driver.hp.AgentType
import com.mmetem55.prytinq.driver.hp.PrinterCondition

/** Builds the RemoteViews of both widgets; the layout is chosen from the widget's current size. */
object WidgetRender {

    private enum class Tone(val color: Int) {
        OK(0xFF2E9E5B.toInt()), WARN(0xFFE0A100.toInt()), ERROR(0xFFD9423A.toInt()), IDLE(0xFF8A8F98.toInt())
    }

    private val ROW = intArrayOf(R.id.widget_row0, R.id.widget_row1, R.id.widget_row2, R.id.widget_row3, R.id.widget_row4, R.id.widget_row5)
    private val SW = intArrayOf(R.id.widget_sw0, R.id.widget_sw1, R.id.widget_sw2, R.id.widget_sw3, R.id.widget_sw4, R.id.widget_sw5)
    private val NM = intArrayOf(R.id.widget_nm0, R.id.widget_nm1, R.id.widget_nm2, R.id.widget_nm3, R.id.widget_nm4, R.id.widget_nm5)
    private val PB = intArrayOf(R.id.widget_pb0, R.id.widget_pb1, R.id.widget_pb2, R.id.widget_pb3, R.id.widget_pb4, R.id.widget_pb5)
    private val PC = intArrayOf(R.id.widget_pc0, R.id.widget_pc1, R.id.widget_pc2, R.id.widget_pc3, R.id.widget_pc4, R.id.widget_pc5)

    // ---- status widget ----

    private enum class StatusSize { SMALL, MEDIUM, LARGE }

    fun status(ctx: Context, s: WidgetSnapshot, stale: Boolean, options: Bundle?): RemoteViews {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // The launcher picks the best fitting entry as the user resizes the widget; the sizes leave room for its default padding.
            return RemoteViews(
                mapOf(
                    SizeF(60f, 24f) to statusViews(ctx, s, stale, StatusSize.SMALL),
                    SizeF(150f, 80f) to statusViews(ctx, s, stale, StatusSize.MEDIUM),
                    SizeF(150f, 210f) to statusViews(ctx, s, stale, StatusSize.LARGE),
                )
            )
        }
        val w = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) ?: 250
        val h = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110) ?: 110
        val size = when {
            w < 180 || h < 100 -> StatusSize.SMALL
            h >= 220 -> StatusSize.LARGE
            else -> StatusSize.MEDIUM
        }
        return statusViews(ctx, s, stale, size)
    }

    private fun statusViews(ctx: Context, s: WidgetSnapshot, stale: Boolean, size: StatusSize): RemoteViews {
        val layout = when (size) {
            StatusSize.SMALL -> R.layout.widget_status_small
            StatusSize.MEDIUM -> R.layout.widget_status_medium
            StatusSize.LARGE -> R.layout.widget_status_large
        }
        val rv = RemoteViews(ctx.packageName, layout)
        val (text, tone) = conditionText(ctx, s)
        var cond = text
        if (size == StatusSize.SMALL && s.connected && s.ink.isNotEmpty()) {
            cond += " · " + ctx.getString(R.string.widget_lowest_ink, s.ink.minOf { it.percent })
        }
        if (stale) cond += " · " + ctx.getString(R.string.widget_stale)
        rv.setTextViewText(R.id.widget_name, if (s.hasPrinter) s.name else ctx.getString(R.string.app_name))
        rv.setTextViewText(R.id.widget_cond, cond)
        rv.setTextColor(R.id.widget_dot, tone.color)
        rv.setOnClickPendingIntent(android.R.id.background, WidgetActions.pending(ctx, WidgetActions.OPEN))

        if (size != StatusSize.SMALL) {
            fillInk(ctx, rv, s)
            rv.setViewVisibility(R.id.widget_ink_none, if (s.hasPrinter && s.connected && s.ink.isEmpty()) View.VISIBLE else View.GONE)
            rv.setTextViewText(R.id.widget_ink_none, ctx.getString(R.string.widget_ink_none))
            rv.setOnClickPendingIntent(R.id.widget_btn_test, WidgetActions.pending(ctx, WidgetActions.PRINT_TEST))
            rv.setOnClickPendingIntent(R.id.widget_btn_scan, WidgetActions.pending(ctx, WidgetActions.SCAN))
            rv.setViewVisibility(R.id.widget_btn_scan, if (s.scan) View.VISIBLE else View.GONE)
        }
        if (size == StatusSize.LARGE) {
            val last = s.last
            if (last != null) {
                val ago = DateUtils.getRelativeTimeSpanString(last.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
                rv.setTextViewText(R.id.widget_lastjob, ctx.getString(if (last.ok) R.string.widget_last_ok else R.string.widget_last_fail, last.label, ago))
                rv.setViewVisibility(R.id.widget_lastjob, View.VISIBLE)
            } else rv.setViewVisibility(R.id.widget_lastjob, View.GONE)
            bindButtons(ctx, rv, s)
            rv.setViewVisibility(R.id.widget_btn_scan, if (s.scan) View.VISIBLE else View.GONE)
        }
        return rv
    }

    private fun fillInk(ctx: Context, rv: RemoteViews, s: WidgetSnapshot) {
        for (i in ROW.indices) {
            val r = s.ink.getOrNull(i)
            if (r == null) { rv.setViewVisibility(ROW[i], View.GONE); continue }
            val color = inkColor(r.type)
            rv.setViewVisibility(ROW[i], View.VISIBLE)
            rv.setTextColor(SW[i], color)
            rv.setTextViewText(NM[i], r.name)
            rv.setProgressBar(PB[i], 100, r.percent, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) rv.setColorStateList(PB[i], "setProgressTintList", ColorStateList.valueOf(color))
            rv.setTextViewText(PC[i], "${r.percent}%")
            rv.setTextColor(PC[i], if (r.low) Tone.WARN.color else ctx.getColor(R.color.widget_fg2))
        }
    }

    private fun inkColor(type: Int): Int = when (type) {
        AgentType.BLACK, AgentType.PHOTO_BLACK -> 0xFF757575.toInt()
        AgentType.CYAN -> 0xFF00A3D9.toInt()
        AgentType.MAGENTA -> 0xFFD6197F.toInt()
        AgentType.YELLOW -> 0xFFE6B800.toInt()
        AgentType.CMY -> 0xFF7A4FD6.toInt()
        AgentType.KCM -> 0xFF3F7F7F.toInt()
        else -> 0xFF607D8B.toInt()
    }

    private fun conditionText(ctx: Context, s: WidgetSnapshot): Pair<String, Tone> {
        if (!s.hasPrinter) return ctx.getString(R.string.widget_no_printer_hint) to Tone.IDLE
        if (!s.connected) return ctx.getString(R.string.widget_not_connected) to Tone.WARN
        s.running?.let { return ctx.getString(R.string.widget_printing_job, it) to Tone.OK }
        val c = runCatching { PrinterCondition.valueOf(s.condition) }.getOrNull() ?: return ctx.getString(R.string.widget_connected) to Tone.OK
        val res = when (c) {
            PrinterCondition.IDLE -> R.string.cond_idle
            PrinterCondition.BUSY -> R.string.cond_busy
            PrinterCondition.PRINTING -> R.string.cond_printing
            PrinterCondition.WARMING_UP -> R.string.cond_warming
            PrinterCondition.POWER_SAVE -> R.string.cond_power_save
            PrinterCondition.CLEANING -> R.string.cond_cleaning
            PrinterCondition.OUT_OF_PAPER -> R.string.cond_no_paper
            PrinterCondition.PAPER_JAM -> R.string.cond_jam
            PrinterCondition.COVER_OPEN -> R.string.cond_cover
            PrinterCondition.CARRIAGE_STALL -> R.string.cond_carriage
            PrinterCondition.CARTRIDGE_MISSING -> R.string.cond_cart_missing
            PrinterCondition.CARTRIDGE_PROBLEM -> R.string.cond_cart_problem
            PrinterCondition.OUT_OF_INK -> R.string.cond_out_of_ink
            PrinterCondition.LOW_INK -> R.string.cond_low_ink
            PrinterCondition.ERROR -> R.string.cond_error
            PrinterCondition.UNKNOWN -> R.string.cond_unknown
        }
        val tone = when (c) {
            PrinterCondition.IDLE, PrinterCondition.BUSY, PrinterCondition.PRINTING, PrinterCondition.WARMING_UP,
            PrinterCondition.POWER_SAVE, PrinterCondition.CLEANING -> Tone.OK
            PrinterCondition.LOW_INK, PrinterCondition.OUT_OF_PAPER, PrinterCondition.COVER_OPEN,
            PrinterCondition.CARTRIDGE_MISSING, PrinterCondition.UNKNOWN -> Tone.WARN
            else -> Tone.ERROR
        }
        return ctx.getString(res) to tone
    }

    // ---- quick actions widget ----

    private enum class ActionsLayout { XS, ROW2, ROW4, GRID, ROW4L }

    fun actions(ctx: Context, s: WidgetSnapshot, options: Bundle?): RemoteViews {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return RemoteViews(
                mapOf(
                    SizeF(24f, 24f) to actionViews(ctx, s, ActionsLayout.XS),
                    SizeF(90f, 24f) to actionViews(ctx, s, ActionsLayout.ROW2),
                    SizeF(150f, 24f) to actionViews(ctx, s, ActionsLayout.ROW4),
                    SizeF(90f, 84f) to actionViews(ctx, s, ActionsLayout.GRID),
                    SizeF(230f, 64f) to actionViews(ctx, s, ActionsLayout.ROW4L),
                )
            )
        }
        val w = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110) ?: 110
        val h = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110) ?: 110
        val l = when {
            w < 110 -> ActionsLayout.XS
            h < 80 -> if (w < 180) ActionsLayout.ROW2 else ActionsLayout.ROW4
            w >= 250 -> ActionsLayout.ROW4L
            else -> ActionsLayout.GRID
        }
        return actionViews(ctx, s, l)
    }

    private fun actionViews(ctx: Context, s: WidgetSnapshot, l: ActionsLayout): RemoteViews {
        val layout = when (l) {
            ActionsLayout.XS -> R.layout.widget_actions_xs
            ActionsLayout.ROW2 -> R.layout.widget_actions_row2
            ActionsLayout.ROW4 -> R.layout.widget_actions_row4
            ActionsLayout.GRID -> R.layout.widget_actions_grid
            ActionsLayout.ROW4L -> R.layout.widget_actions_row4l
        }
        val rv = RemoteViews(ctx.packageName, layout)
        rv.setOnClickPendingIntent(android.R.id.background, WidgetActions.pending(ctx, WidgetActions.OPEN))
        bindButtons(ctx, rv, s)
        return rv
    }

    private fun bindButtons(ctx: Context, rv: RemoteViews, s: WidgetSnapshot) {
        rv.setOnClickPendingIntent(R.id.widget_btn_photo, WidgetActions.pending(ctx, WidgetActions.PRINT_LAST_PHOTO))
        rv.setOnClickPendingIntent(R.id.widget_btn_test, WidgetActions.pending(ctx, WidgetActions.PRINT_TEST))
        rv.setOnClickPendingIntent(R.id.widget_btn_scan, WidgetActions.pending(ctx, WidgetActions.SCAN))
        rv.setOnClickPendingIntent(R.id.widget_btn_connect, WidgetActions.pending(ctx, if (s.connected) WidgetActions.OPEN else WidgetActions.CONNECT))
        rv.setTextViewText(R.id.widget_lbl_connect, ctx.getString(if (s.connected) R.string.widget_act_open else R.string.widget_act_connect))
    }
}
