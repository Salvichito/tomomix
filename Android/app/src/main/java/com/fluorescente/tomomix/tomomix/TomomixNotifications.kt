package com.fluorescente.tomomix.tomomix

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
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

    fun cancel() {
        val ctx = TomomixApp.instance
        WorkManager.getInstance(ctx).cancelAllWorkByTag(TAG)
        val alarms = ctx.getSystemService(AlarmManager::class.java)
        for (i in 0 until MAX) alarms.cancel(alarm(ctx, "$TAG-$i"))
        alarms.cancel(alarm(ctx, GROW))
    }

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
            .setInputData(Data.Builder().putString("title", title).putString("body", body).putInt("id", notificationId).putString("name", name).build())
            .build()
        wm.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, req)
        // An idle phone can hold that work back for hours; an alarm goes off within
        // minutes, but is lost when the phone restarts. Whichever comes first calls the other off.
        val ctx = TomomixApp.instance
        ctx.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + delayMs, alarm(ctx, name, title, body, notificationId),
        )
    }

    private fun alarm(ctx: Context, name: String, title: String? = null, body: String? = null, notificationId: Int = 4242): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, 0,
            Intent(ctx, CallReceiver::class.java).setData(Uri.fromParts("tomomixcall", name, null))
                .putExtra("title", title).putExtra("body", body).putExtra("id", notificationId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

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
        val it = pet ?: tr(R.string.your_tomomix)
        val you = player?.let { ", $it" } ?: ""
        return when (stage) {
            TomoCharacter.Stage.baby -> tr(R.string.x_is_here_x, it, you)
            TomoCharacter.Stage.child -> tr(R.string.x_isn_t_a_baby_anymore_come_see_who_they, it, you)
            TomoCharacter.Stage.teen -> tr(R.string.x_just_became_a_teen_come_see_who_they_b, it, you)
            TomoCharacter.Stage.adult -> tr(R.string.x_is_all_grown_up_come_meet_the_adult_x, it, you)
        }
    }

    fun message(kind: TomoBrain.CallKind, turn: Int, pet: String?, player: String?): String {
        val it = pet ?: tr(R.string.your_tomomix)
        val you = player?.let { ", $it" } ?: ""
        val options = when (kind) {
            TomoBrain.CallKind.hunger -> listOf(tr(R.string.x_is_hungry_x, it, you), tr(R.string.a_little_tummy_is_rumbling), tr(R.string.x_is_calling_food_please, it))
            TomoBrain.CallKind.happiness -> listOf(tr(R.string.x_wants_some_company_x, it, you), tr(R.string.x_is_feeling_a_bit_lonely, it), tr(R.string.x_misses_you_x, it, you))
            TomoBrain.CallKind.bedtime -> listOf(tr(R.string.x_fell_asleep_with_the_light_on, it), tr(R.string.bedtime_x_x_needs_the_light_off, you, it))
            TomoBrain.CallKind.misbehavior -> listOf(tr(R.string.x_is_calling_for_you_x, it, you), tr(R.string.x_wants_your_attention, it))
            TomoBrain.CallKind.critical -> listOf(tr(R.string.x_is_very_sick_and_needs_you_now_x, it, you))
        }
        return options[turn % options.size]
    }

    class CallWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
        override fun doWork(): Result {
            val ctx = applicationContext
            inputData.getString("name")?.let { ctx.getSystemService(AlarmManager::class.java).cancel(alarm(ctx, it)) }
            Notifier.tomomix(inputData.getString("title") ?: "Tomomix", inputData.getString("body") ?: "", inputData.getInt("id", 4242))
            return Result.success()
        }
    }

    class CallReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            intent.data?.schemeSpecificPart?.let { WorkManager.getInstance(ctx).cancelUniqueWork(it) }
            Notifier.tomomix(intent.getStringExtra("title") ?: "Tomomix", intent.getStringExtra("body") ?: "", intent.getIntExtra("id", 4242))
        }
    }
}
