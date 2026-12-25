package com.wiflyly.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Android 17 guards all LAN traffic behind this runtime permission. */
const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

fun hasLocalNetwork(context: Context) =
    Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

fun ensurePermissions(activity: Activity, ready: () -> Unit) {
    val wanted = buildList {
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 37) add(LOCAL_NETWORK)
    }.filter { activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    if (wanted.isEmpty()) ready() else {
        activity.requestPermissions(wanted.toTypedArray(), 1)
        if (hasLocalNetwork(activity)) ready()
    }
}
