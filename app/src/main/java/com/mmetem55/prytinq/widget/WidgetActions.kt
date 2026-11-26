package com.mmetem55.prytinq.widget

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.mmetem55.prytinq.MainActivity
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.ui.PrinterViewModel
import com.mmetem55.prytinq.ui.ScanMode
import com.mmetem55.prytinq.ui.ScanViewModel

/** Intent actions sent by widgets, shortcuts, tiles and Assistant to [MainActivity]. */
object WidgetActions {
    const val PRINT_TEST = "com.mmetem55.prytinq.action.PRINT_TEST"
    const val SCAN = "com.mmetem55.prytinq.action.SCAN"
    const val PRINT_LAST_PHOTO = "com.mmetem55.prytinq.action.PRINT_LAST_PHOTO"
    const val CONNECT = "com.mmetem55.prytinq.action.CONNECT"
    const val OPEN = Intent.ACTION_MAIN

    val ALL = setOf(PRINT_TEST, SCAN, PRINT_LAST_PHOTO, CONNECT)

    /** Assistant's OPEN_APP_FEATURE passes the matched shortcut id in this extra. */
    const val EXTRA_FEATURE = "featureParam"

    fun intent(ctx: Context, action: String): Intent =
        Intent(ctx, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    fun pending(ctx: Context, action: String): PendingIntent =
        PendingIntent.getActivity(ctx, action.hashCode(), intent(ctx, action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Maps a shortcut id from Assistant (or a launcher) to one of the actions above. */
    fun fromFeature(id: String?): String? = when (id) {
        "widget_scan" -> SCAN
        "widget_test" -> PRINT_TEST
        "widget_photo" -> PRINT_LAST_PHOTO
        "widget_connect" -> CONNECT
        else -> null
    }
}

/**
 * Runs the actions of [WidgetActions] inside [MainActivity]. Constructed as an Activity property so its result launchers are registered before the
 * Activity starts.
 */
class ShortcutActions(private val activity: ComponentActivity) {
    private var vm: PrinterViewModel? = null

    private val photoPicker = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm?.importUris(uris)
    }
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) printLatest() else pickPhoto()
    }

    private val photoPermission: String
        get() = if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_IMAGES else android.Manifest.permission.READ_EXTERNAL_STORAGE

    /** Returns true when [intent] was one of ours (and consumes it). */
    fun dispatch(intent: Intent, vm: PrinterViewModel, scanVm: ScanViewModel): Boolean {
        val action = when {
            intent.action in WidgetActions.ALL -> intent.action
            intent.action == Intent.ACTION_VIEW -> WidgetActions.fromFeature(intent.getStringExtra(WidgetActions.EXTRA_FEATURE) ?: intent.getStringExtra("feature"))
            else -> null
        } ?: return false
        this.vm = vm
        when (action) {
            WidgetActions.PRINT_TEST -> vm.printTestPage()
            WidgetActions.SCAN -> scanVm.open(ScanMode.DOCUMENT)
            WidgetActions.CONNECT -> vm.connect()
            WidgetActions.PRINT_LAST_PHOTO -> {
                if (activity.checkSelfPermission(photoPermission) == android.content.pm.PackageManager.PERMISSION_GRANTED) printLatest()
                else permission.launch(photoPermission)
            }
        }
        // Consume so a rotation does not run the action again.
        intent.action = Intent.ACTION_MAIN
        return true
    }

    private fun printLatest() {
        val uri = latestImage(activity)
        if (uri != null) vm?.importUris(listOf(uri))
        else {
            Toast.makeText(activity, activity.getString(R.string.widget_photo_none), Toast.LENGTH_LONG).show()
            pickPhoto()
        }
    }

    private fun pickPhoto() { photoPicker.launch(arrayOf("image/*")) }

    private fun latestImage(ctx: Context): Uri? = runCatching {
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val args = Bundle().apply {
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media.DATE_ADDED))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
        }
        ctx.contentResolver.query(base, arrayOf(MediaStore.Images.Media._ID), args, null)?.use { c ->
            if (c.moveToFirst()) ContentUris.withAppendedId(base, c.getLong(0)) else null
        }
    }.getOrNull()
}

/** Dynamic launcher shortcut that carries the active printer's name (the static ones live in res/xml/widget_shortcuts.xml). */
object Shortcuts {
    fun publishDynamic(ctx: Context, printerName: String) {
        if (printerName.isBlank() || WidgetStore.lastShortcutName(ctx) == printerName) return
        runCatching {
            val sc = ShortcutInfoCompat.Builder(ctx, "widget_dyn_printer")
                .setShortLabel(printerName.take(24))
                .setLongLabel(ctx.getString(R.string.widget_dyn_open, printerName))
                .setIcon(IconCompat.createWithResource(ctx, R.drawable.widget_sc_printer))
                .setIntent(WidgetActions.intent(ctx, WidgetActions.OPEN))
                .setRank(5)
                .build()
            // Rate-limited by Android while the app is in the background: only remember the name when it was accepted.
            if (ShortcutManagerCompat.setDynamicShortcuts(ctx, listOf(sc))) WidgetStore.setLastShortcutName(ctx, printerName)
        }
    }
}
