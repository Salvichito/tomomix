package com.fluorescente.tomomix.core

import androidx.annotation.StringRes
import com.fluorescente.tomomix.TomomixApp

/**
 * Text in the app's current language (res/values = English, res/values-es = Spanish).
 *
 * Works from anywhere, composables included: it reads the application's own
 * resources, which Android keeps in the language the person chose (system
 * language, or the per-app language in Android 13+ Settings).
 */
fun tr(@StringRes id: Int, vararg args: Any?): String =
    if (args.isEmpty()) TomomixApp.instance.getString(id) else TomomixApp.instance.getString(id, *args)
