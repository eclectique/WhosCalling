package ua.antispam.whocalls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract

/** Numbers saved in the phone book are never sent to the website. */
object Contacts {
    enum class Membership { SAVED, NOT_SAVED, UNAVAILABLE }

    /** Membership, not the display name: an unnamed contact is still a saved number. */
    fun isSaved(context: Context, number: String): Boolean = membership(context, number) == Membership.SAVED

    /** A crashed provider or revoked permission is not evidence that a number is absent. */
    fun membership(context: Context, number: String): Membership {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return Membership.UNAVAILABLE
        }
        val key = NumberNormalizer.key(number) ?: return Membership.NOT_SAVED
        var unavailable = false
        // The international form also strips extra-line service prefixes before asking the provider.
        for (candidate in listOf(number, "+$key").distinct()) {
            val found = try {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(candidate))
                context.contentResolver
                    .query(uri, arrayOf(ContactsContract.PhoneLookup._ID), null, null, null)
                    ?.use { it.moveToFirst() }
            } catch (_: Exception) {
                null
            }
            if (found == true) return Membership.SAVED
            if (found == null) unavailable = true
        }
        return if (unavailable) Membership.UNAVAILABLE else Membership.NOT_SAVED
    }
}
