package app.cosys.core

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.SubscriptionManager

object Sims {
    /**
     * The subscription a call or text from the Mac goes out on: the SIM [sub] if it's still active, or for a Mac
     * that only sends a slot, the SIM in [slot]. Null means the phone's default (also when the chosen SIM was
     * switched off or swapped out).
     */
    @SuppressLint("MissingPermission")
    fun pick(ctx: Context, sub: Int, slot: Int): Int? = runCatching {
        val sm = ctx.getSystemService(SubscriptionManager::class.java)
        when {
            sub >= 0 -> sm.getActiveSubscriptionInfo(sub)?.subscriptionId
            slot >= 0 -> sm.getActiveSubscriptionInfoForSimSlotIndex(slot)?.subscriptionId
            else -> null
        }
    }.getOrNull()
}
