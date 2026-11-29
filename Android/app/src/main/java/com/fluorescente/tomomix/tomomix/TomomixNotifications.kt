package com.fluorescente.tomomix.tomomix

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.ui.Notifier
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Tomomix's calls while the app is closed (iOS TomomixNotifications): the
 * pet is pure arithmetic, so its next calls can be worked out ahead of
 * time and scheduled, instead of anything running in the background.
 */
object TomomixNotifications {
    private const val TAG = "tomomix-call"
    private const val LOOK_AHEAD_MIN = 48 * 60
    private const val MAX = 20

    fun cancel() { WorkManager.getInstance(TomomixApp.instance).cancelAllWorkByTag(TAG) }

    fun schedule(file: TomomixStore.SaveFile, now: Long = System.currentTimeMillis()) {
        Thread {
            cancel()
            if (!TomoCareSettings.notifications || file.pausedAt != null || file.waitingForStar) return@Thread
            val pet = file.petName?.takeIf { it.isNotEmpty() }
            val player = TomomixController.playerName?.takeIf { it.isNotEmpty() }
            val copy = TomomixStore.json.decodeFromString(TomoBrain.serializer(),
                TomomixStore.json.encodeToString(TomoBrain.serializer(), file.brain))
            val simNow = now + file.timeOffset
            copy.advance(simNow)
            val calls = mutableListOf<Pair<Long, TomoBrain.CallKind>>()
            var minute = 1
            while (minute <= LOOK_AHEAD_MIN && calls.size < MAX && copy.phase != TomoBrain.Phase.departed) {
                for (e in copy.advance(simNow + minute * 60_000L)) {
                    if (e is TomoBrain.Event.CallStarted) calls += (copy.clock - file.timeOffset) to e.kind
                }
                minute++
            }
            val wm = WorkManager.getInstance(TomomixApp.instance)
            val turn = HashMap<TomoBrain.CallKind, Int>()
            val start = Random.nextInt(6)
            calls.forEachIndexed { i, (at, kind) ->
                val wait = at - now
                if (wait < 1000) return@forEachIndexed
                val n = turn.getOrDefault(kind, start); turn[kind] = n + 1
                enqueue(wm, "$TAG-$i", wait, pet ?: "Tomomix", message(kind, n, pet, player))
            }
        }.start()
    }

    private fun enqueue(wm: WorkManager, name: String, delayMs: Long, title: String, body: String) {
        val req = OneTimeWorkRequestBuilder<CallWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .addTag(TAG)
            .setInputData(Data.Builder().putString("title", title).putString("body", body).build())
            .build()
        wm.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, req)
    }

    fun message(kind: TomoBrain.CallKind, turn: Int, pet: String?, player: String?): String {
        val it = pet ?: "Your tomomix"
        val you = player?.let { ", $it" } ?: ""
        val options = when (kind) {
            TomoBrain.CallKind.hunger -> listOf("$it is hungry$you!", "A little tummy is rumbling.", "$it is calling: food, please!")
            TomoBrain.CallKind.happiness -> listOf("$it wants some company$you.", "$it is feeling a bit lonely.", "$it misses you$you.")
            TomoBrain.CallKind.bedtime -> listOf("$it fell asleep with the light on.", "Bedtime$you! $it needs the light off.")
            TomoBrain.CallKind.misbehavior -> listOf("$it is calling for you$you.", "$it wants your attention.")
            TomoBrain.CallKind.critical -> listOf("$it is very sick and needs you now$you.")
        }
        return options[turn % options.size]
    }

    class CallWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
        override fun doWork(): Result {
            Notifier.tomomix(inputData.getString("title") ?: "Tomomix", inputData.getString("body") ?: "")
            return Result.success()
        }
    }
}
