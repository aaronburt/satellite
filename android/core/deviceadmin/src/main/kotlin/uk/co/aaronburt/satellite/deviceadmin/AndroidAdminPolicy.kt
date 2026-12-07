package uk.co.aaronburt.satellite.deviceadmin

import android.app.admin.DevicePolicyManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** [AdminPolicy] on the real [DevicePolicyManager]. */
class AndroidAdminPolicy @Inject constructor(
    @ApplicationContext context: Context,
    private val component: AdminComponent
) : AdminPolicy {

    private val manager: DevicePolicyManager? = context.getSystemService(DevicePolicyManager::class.java)

    override fun isActive(): Boolean = manager?.isAdminActive(component.name) == true

    override fun lockNow() {
        manager?.lockNow()
    }

    override fun failedAttempts(): Int = manager?.currentFailedPasswordAttempts ?: 0

    override fun remove() {
        manager?.removeActiveAdmin(component.name)
    }
}
