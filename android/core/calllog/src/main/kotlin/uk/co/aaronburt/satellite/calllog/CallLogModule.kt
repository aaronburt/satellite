package uk.co.aaronburt.satellite.calllog

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class CallLogModule {

    @Binds
    abstract fun reader(impl: AndroidCallLogReader): CallLogReader

    @Binds
    abstract fun watcher(impl: AndroidCallLogWatcher): CallLogWatcher

    @Binds
    abstract fun states(impl: CallLogStateStore): CallLogStates
}
