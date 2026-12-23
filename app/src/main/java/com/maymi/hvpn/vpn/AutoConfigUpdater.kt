package com.maymi.hvpn.vpn

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/** Schedules free public community-feed refreshes; never silently starts a VPN. */
object AutoConfigUpdater {
    private const val PERIODIC_NAME = "hvpn-community-config-refresh"
    private const val INITIAL_NAME = "hvpn-community-config-initial"

    fun schedule(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val periodic = PeriodicWorkRequestBuilder<CommunityConfigRefreshWorker>(12, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, periodic
        )
        val initial = OneTimeWorkRequestBuilder<CommunityConfigRefreshWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            INITIAL_NAME, ExistingWorkPolicy.KEEP, initial
        )
    }
}
