package uk.co.aaronburt.satellite.app.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import uk.co.aaronburt.satellite.common.coroutines.ApplicationScope
import uk.co.aaronburt.satellite.common.coroutines.DefaultDispatchersProvider
import uk.co.aaronburt.satellite.common.coroutines.DispatchersProvider
import uk.co.aaronburt.satellite.datastore.DataStoreSettingsRepository
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.findphone.AlarmSound
import uk.co.aaronburt.satellite.findphone.AndroidAlarmSound
import uk.co.aaronburt.satellite.findphone.AndroidLocationFinder
import uk.co.aaronburt.satellite.findphone.DefaultFindPhone
import uk.co.aaronburt.satellite.findphone.FindPhone
import uk.co.aaronburt.satellite.findphone.LocationFinder
import uk.co.aaronburt.satellite.mqtt.HiveMqttClient
import uk.co.aaronburt.satellite.mqtt.MqttClient
import uk.co.aaronburt.satellite.reporter.ControlButtonsInstaller
import uk.co.aaronburt.satellite.reporter.HomeAssistantControlButtons

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDispatchersProvider(): DispatchersProvider = DefaultDispatchersProvider()

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun provideSettingsRepository(@ApplicationContext context: Context): SettingsRepository =
        DataStoreSettingsRepository(context)

    @Provides
    @Singleton
    fun provideMqttClient(impl: HiveMqttClient): MqttClient = impl

    @Provides
    @Singleton
    fun provideAlarmSound(impl: AndroidAlarmSound): AlarmSound = impl

    @Provides
    @Singleton
    fun provideLocationFinder(impl: AndroidLocationFinder): LocationFinder = impl

    @Provides
    @Singleton
    fun provideFindPhone(impl: DefaultFindPhone): FindPhone = impl

    @Provides
    @Singleton
    fun provideControlButtonsInstaller(impl: HomeAssistantControlButtons): ControlButtonsInstaller = impl
}
