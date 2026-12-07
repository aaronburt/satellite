package uk.co.aaronburt.satellite.app.di

import android.content.ComponentName
import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import uk.co.aaronburt.satellite.app.service.SatelliteDeviceAdminReceiver
import uk.co.aaronburt.satellite.deviceadmin.AdminComponent
import uk.co.aaronburt.satellite.deviceadmin.AdminPolicy
import uk.co.aaronburt.satellite.deviceadmin.AndroidAdminPolicy
import uk.co.aaronburt.satellite.deviceadmin.DefaultDeviceAdmin
import uk.co.aaronburt.satellite.deviceadmin.DeviceAdmin
import uk.co.aaronburt.satellite.reporter.UnlockAlertRelay
import uk.co.aaronburt.satellite.reporter.UnlockAlerts

/** The opt-in device admin: the system's view of it, and where its wrong-unlock reports go. */
@Module
@InstallIn(SingletonComponent::class)
object DeviceAdminModule {

    @Provides
    @Singleton
    fun provideAdminComponent(@ApplicationContext context: Context): AdminComponent =
        AdminComponent(ComponentName(context, SatelliteDeviceAdminReceiver::class.java))

    @Provides
    @Singleton
    fun provideAdminPolicy(impl: AndroidAdminPolicy): AdminPolicy = impl

    @Provides
    @Singleton
    fun provideDeviceAdmin(impl: DefaultDeviceAdmin): DeviceAdmin = impl

    @Provides
    @Singleton
    fun provideUnlockAlerts(impl: UnlockAlertRelay): UnlockAlerts = impl
}
