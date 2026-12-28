package com.vyto4ka.vyspot.privilege

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/**
 * Dedicated `ContentProvider` receiving `IBinder` registration from `VyspotShellMain` (`UID 2000` / `UID 0`).
 * Enforces caller UID (`0`, `2000`, or `myUid()`) and 256-bit constant-time session token verification.
 */
class HelperBinderProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callingUid = Binder.getCallingUid()
        if (!isAuthorizedHelperCallerUid(callingUid, Process.myUid())) {
            throw SecurityException("Unauthorized calling UID for HelperBinderProvider: $callingUid")
        }
        if (method != HelperClient.METHOD_REGISTER) {
            return null
        }

        val token = arg ?: extras?.getString(HelperClient.EXTRA_TOKEN)
        val binder = extras?.getBinder(HelperClient.EXTRA_BINDER)
            ?: throw SecurityException("Missing helper IBinder in Bundle")

        if (!HelperClient.acceptIncomingBinder(token, binder)) {
            throw SecurityException("Invalid session token in HelperBinderProvider")
        }

        return Bundle().apply {
            putBinder(HelperClient.EXTRA_CLIENT_BINDER, HelperClient.clientLifetimeBinder)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        internal fun isAuthorizedHelperCallerUid(callingUid: Int, appUid: Int): Boolean =
            callingUid == 2000 || callingUid == 0 || callingUid == appUid
    }
}
