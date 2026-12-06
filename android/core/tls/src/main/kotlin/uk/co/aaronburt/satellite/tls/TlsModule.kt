package uk.co.aaronburt.satellite.tls

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class TlsModule {

    @Binds
    abstract fun systemKeys(impl: KeyChainSystemKeys): SystemKeys
}
