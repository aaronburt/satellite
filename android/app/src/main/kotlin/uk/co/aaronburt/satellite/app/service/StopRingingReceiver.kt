package uk.co.aaronburt.satellite.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import uk.co.aaronburt.satellite.findphone.AndroidAlarmSound
import uk.co.aaronburt.satellite.findphone.FindPhone

/** Silences the "Find my phone" alarm when its notification's Stop button is pressed. */
@AndroidEntryPoint
class StopRingingReceiver : BroadcastReceiver() {

    @Inject
    lateinit var findPhone: FindPhone

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AndroidAlarmSound.ACTION_STOP) findPhone.stopRinging()
    }
}
