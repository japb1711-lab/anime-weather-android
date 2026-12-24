package io.github.animeweather.work

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.animeweather.data.WeatherRepository
import io.github.animeweather.widget.WeatherWidget
import java.io.IOException
import java.util.concurrent.TimeUnit

class WeatherSyncWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val result = WeatherRepository.getInstance(applicationContext).refreshLast()
        WeatherWidget().updateAll(applicationContext)
        return if (result.exceptionOrNull() is IOException) Result.retry() else Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<WeatherSyncWorker>(30, TimeUnit.MINUTES)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "weather-sync", ExistingPeriodicWorkPolicy.KEEP, request
            )
        }
    }
}
