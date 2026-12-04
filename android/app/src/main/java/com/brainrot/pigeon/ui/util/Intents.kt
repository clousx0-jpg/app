package com.brainrot.pigeon.ui.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/** يفتح رابطاً خارجياً في التطبيق المناسب، ويرجع false إذا ما فيه تطبيق يقبله. */
fun openExternal(context: Context, url: String): Boolean {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
    return openUri(context, uri)
}

fun openUri(context: Context, uri: Uri): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, uri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return runCatching { context.startActivity(intent) }.isSuccess
}

fun toast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
