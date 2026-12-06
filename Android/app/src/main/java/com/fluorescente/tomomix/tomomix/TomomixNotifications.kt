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

    private const val GROW = "tomomix-grow"

    fun cancel() { WorkManager.getInstance(TomomixApp.instance).cancelAllWorkByTag(TAG) }

    fun schedule(file: TomomixStore.SaveFile, now: Long = System.currentTimeMillis()) {
        Thread {
            cancel()
            if (!TomoCareSettings.notifications || file.pausedAt != null || file.waitingForStar) return@Thread
            val pet = file.petName?.takeIf { it.isNotEmpty() }
            val player: String? = null // the player's own name is no longer asked for or used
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
            val growUp = nextGrowUp(TomomixStore.json.decodeFromString(TomoBrain.serializer(),
                TomomixStore.json.encodeToString(TomoBrain.serializer(), file.brain)), simNow, file.timeOffset)
            val wm = WorkManager.getInstance(TomomixApp.instance)
            val turn = HashMap<TomoBrain.CallKind, Int>()
            val start = Random.nextInt(6)
            calls.forEachIndexed { i, (at, kind) ->
                val wait = at - now
                if (wait < 1000) return@forEachIndexed
                val n = turn.getOrDefault(kind, start); turn[kind] = n + 1
                enqueue(wm, "$TAG-$i", wait, pet ?: "Tomomix", message(kind, n, pet, player))
            }
            growUp?.let { (at, stage) ->
                val wait = at - now
                if (wait >= 1000) enqueue(wm, GROW, wait, pet ?: "Tomomix", growUpMessage(stage, pet, player), notificationId = 4243)
            }
        }.start()
    }

    private fun enqueue(wm: WorkManager, name: String, delayMs: Long, title: String, body: String, notificationId: Int = 4242) {
        val req = OneTimeWorkRequestBuilder<CallWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .addTag(TAG)
            .setInputData(Data.Builder().putString("title", title).putString("body", body).putInt("id", notificationId).build())
            .build()
        wm.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, req)
    }

    /**
     * When it next grows up, on the phone's clock, within the look-ahead
     * (iOS nextGrowUp). Growing up runs on awake time alone, so the moment
     * is known ahead; this plays its own copy that's looked after every
     * minute, so a neglected copy can't depart first. Only the next change
     * is reported, and the message never names the new character.
     */
    private fun nextGrowUp(brain: TomoBrain, simNow: Long, timeOffset: Long): Pair<Long, TomoCharacter.Stage>? {
        brain.advance(simNow)
        for (minute in 1..LOOK_AHEAD_MIN) {
            if (brain.phase == TomoBrain.Phase.departed) return null
            for (e in brain.advance(simNow + minute * 60_000L)) {
                if (e is TomoBrain.Event.Evolved) return (brain.clock - timeOffset) to e.to.stage
            }
            if (brain.misbehaving) brain.scold()
            while (brain.hunger < TomoRules.maxLevel && brain.feedMeal() == TomoBrain.FoodResult.ate) {}
            while (brain.happiness < TomoRules.maxLevel && brain.feedSnack() == TomoBrain.FoodResult.ate) {}
            if (brain.poop > 0) { brain.clean(false); brain.clean(true) }
            if (brain.sick) brain.giveMedicine()
            if (brain.asleep && brain.lightsOn) brain.setLights(false)
        }
        return null
    }

    /** It grew up. Says which stage it reached, never which character. */
    fun growUpMessage(stage: TomoCharacter.Stage, pet: String?, player: String?): String {
        val it = pet ?: "Your tomomix"
        val you = player?.let { ", $it" } ?: ""
        return when (stage) {
            TomoCharacter.Stage.baby -> "$it is here$you!"
            TomoCharacter.Stage.child -> "$it isn't a baby anymore! Come see who they became$you."
            TomoCharacter.Stage.teen -> "$it just became a teen! Come see who they became$you."
            TomoCharacter.Stage.adult -> "$it is all grown up! Come meet the adult$you."
        }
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
            Notifier.tomomix(inputData.getString("title") ?: "Tomomix", inputData.getString("body") ?: "", inputData.getInt("id", 4242))
            return Result.success()
        }
    }
}
