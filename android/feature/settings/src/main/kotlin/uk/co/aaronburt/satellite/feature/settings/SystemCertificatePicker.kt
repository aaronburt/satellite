package uk.co.aaronburt.satellite.feature.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.security.KeyChain

/**
 * Opens Android's own certificate chooser, which lists the client certificates installed on the
 * device and asks the user to let this app use one. [onChosen] gets the alias, or `null` if they
 * cancelled. It is called on a background thread.
 */
internal fun chooseSystemCertificate(activity: Activity, onChosen: (String?) -> Unit) {
    KeyChain.choosePrivateKeyAlias(
        activity,
        { alias -> onChosen(alias) },
        null, // any key type
        null, // any issuer
        null, // no host to preselect for
        -1,
        null,
    )
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
