package com.fluorescente.tomomix.tomomix

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import com.fluorescente.tomomix.core.A11y
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.ui.PausedBadge
import com.fluorescente.tomomix.ui.tomoStyle
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** The room drawing's ink: icons over the scene, whatever the app theme. */
private val ROOM_INK = Color(0xFF1D173C)
/** Text and one-color art on the tomomix's panels: dark on the light panel, light on the dark one. */
private val INK: Color @Composable get() = if (com.fluorescente.tomomix.ui.isAppDark()) Color(0xFFF1EEFF) else ROOM_INK
/** The tomomix's panels (menus, album, welcome, name question), following the app theme. */
private val PANEL: Color @Composable get() =
    if (com.fluorescente.tomomix.ui.isAppDark()) Color(0xFF221D3D).copy(alpha = 0.94f) else Color.White.copy(alpha = 0.94f)
private val GREEN = Color(0xFF7BC188)
private val RED = Color(0xFFEC4646)

internal fun iconArt(i: TomomixController.Icon) = when (i) {
    TomomixController.Icon.album -> "t7-icon-memory"
    else -> "tomo-icon-${i.name}"
}

private const val RETRO_PX = 128

/** Tomomix's whole screen, [side] square (iOS TomoScreen). */
@Composable
fun TomomixScreen(m: TomomixController, side: Dp, isCurrent: Boolean = true) {
    val version by m.version.collectAsState()
    val renderer = remember { TomoSceneRenderer() }
    @Suppress("UNUSED_VARIABLE") val settingsTick by com.fluorescente.tomomix.data.Settings.changes.collectAsState()
    val retro = com.fluorescente.tomomix.data.Settings.tomoRetro
    val retroBitmap = remember { Bitmap.createBitmap(RETRO_PX, RETRO_PX, Bitmap.Config.ARGB_8888) }
    val sidePx = with(LocalDensity.current) { side.toPx() }
    var frameTime by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Lets the controller grab a picture for the widget, photos, videos and backups.
    // Photos and videos ask from background threads, so pictures have a renderer of
    // their own (one at a time): sharing the screen's crashed when both drew at once.
    val pictures = remember { TomoSceneRenderer() }
    LaunchedEffect(m, sidePx) {
        m.snapshot = { px ->
            val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            synchronized(pictures) {
                pictures.matchPlant(renderer)
                pictures.draw(android.graphics.Canvas(bmp), px.toFloat(), m, System.currentTimeMillis(), com.fluorescente.tomomix.data.Settings.tomoPaper)
            }
            bmp
        }
    }
    // 30 fps while live; frozen while paused (the iOS TimelineView).
    LaunchedEffect(m, m.paused, m.isRunning, version) {
        if (m.paused || !m.isRunning) { frameTime = System.currentTimeMillis(); return@LaunchedEffect }
        var last = 0L
        while (true) {
            withFrameMillis { t ->
                if (t - last >= 33) { last = t; frameTime = System.currentTimeMillis() }
            }
        }
    }

    // Android Back closes the open panel, game, icon cursor or welcome first; `version` above recomposes this.
    // Only on the page actually showing: a neighbour page composed mid-swipe must not swallow Back.
    androidx.activity.compose.BackHandler(enabled = isCurrent && m.backCloses) { m.back() }

    // TalkBack: shooting stars are passing; say how to catch one.
    LaunchedEffect(m.waitingForStar) { if (m.waitingForStar) A11y.announce(tr(R.string.a11y_star_cue)) }

    Box(Modifier.size(side).clip(RoundedCornerShape(side * 0.08f))) {
        val petLabel = tr(R.string.a11y_action_pet)
        Canvas(
            // TalkBack: the room is one element that describes the tomomix;
            // a double-tap does what a tap on the screen does.
            Modifier.fillMaxSize().semantics {
                contentDescription = m.displayName
                stateDescription = m.accessibilityDescription
                onClick {
                    if (m.waitingForStar) m.catchPassingStar()
                    else if (!(m.brain.phase == TomoBrain.Phase.star && !m.paused && m.tapStar())) m.tapScreen()
                    true
                }
                customActions = listOf(CustomAccessibilityAction(petLabel) {
                    if (!(m.brain.phase == TomoBrain.Phase.alive && m.tapPet())) m.tapScreen()
                    true
                })
            }.pointerInput(m) {
                detectTapGestures { p ->
                    if (m.paused) { m.tapScreen(); return@detectTapGestures }
                    if (m.waitingForStar) { m.catchPassingStar(); return@detectTapGestures }
                    // The fallen star pulsing: a tap makes it glow and takes a second
                    // off its countdown (anywhere on the screen, like catching it).
                    if (m.brain.phase == TomoBrain.Phase.star && m.tapStar()) return@detectTapGestures
                    val t = (m.frozenAt ?: System.currentTimeMillis()) / 1000.0
                    // A poop pile first (it's drawn in front of the pet), then the pet.
                    if (m.brain.phase == TomoBrain.Phase.alive) {
                        val spot = TomoSceneRenderer.poopHit(m.brain.piles(m.outdoors), size.width.toFloat(), p.x, p.y)
                        if (spot != null && m.tapPoop(spot)) return@detectTapGestures
                    }
                    if (m.brain.phase == TomoBrain.Phase.alive && TomoSceneRenderer.petHit(m.brain, t, size.width.toFloat(), p.x, p.y, m.grumpyStep) &&
                        m.tapPet(awayRight = p.x < TomoSceneRenderer.petCenterX(m.brain, t, size.width.toFloat(), m.grumpyStep))) return@detectTapGestures
                    m.tapScreen()
                }
            },
        ) {
            @Suppress("UNUSED_EXPRESSION") frameTime
            val paper = com.fluorescente.tomomix.data.Settings.tomoPaper
            if (retro) {
                // Retro Screen: drawn at the colour Tamas' 128 dots across,
                // blown up without smoothing, under their scanlines.
                val b = retroBitmap
                b.eraseColor(0)
                renderer.retro = true
                renderer.draw(android.graphics.Canvas(b), RETRO_PX.toFloat(), m, frameTime, paper)
                drawImage(b.asImageBitmap(), dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()),
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
            } else {
                renderer.retro = false
                drawIntoCanvas { renderer.draw(it.nativeCanvas, size.width, m, frameTime, paper) }
            }
        }
        if (retro) com.fluorescente.tomomix.ui.LcdEffect(Modifier.fillMaxSize(), RETRO_PX, glare = com.fluorescente.tomomix.data.Settings.screenGlare)
        // Words (hints, captions, the sky's and the farewell's) stay sharp above the big pixels, as on iOS.
        if (retro) Canvas(Modifier.fillMaxSize()) {
            @Suppress("UNUSED_EXPRESSION") frameTime
            drawIntoCanvas { renderer.wordsLayer(it.nativeCanvas, size.width, m, frameTime) }
        }

        // Icons, top and bottom rows. They fade out as the view tilts up to
        // the sky for a new star, and back in after.
        AnimatedVisibility(!m.waitingForStar, enter = fadeIn(tween(500)), exit = fadeOut(tween(500))) {
            val brain = m.brain
            fun onDark(top: Boolean) = brain.phase != TomoBrain.Phase.alive || !brain.lightsOn ||
                (m.outdoors && top && TomoSceneRenderer.timeOfDay(m.simTime(System.currentTimeMillis()), true) == "night")
            Column(Modifier.fillMaxSize()) {
                IconRow(m, listOf(TomomixController.Icon.food, TomomixController.Icon.light, TomomixController.Icon.game,
                    TomomixController.Icon.medicine, TomomixController.Icon.star), onDark(true), side)
                Spacer(Modifier.weight(1f))
                IconRow(m, listOf(TomomixController.Icon.clean, TomomixController.Icon.status, TomomixController.Icon.discipline,
                    TomomixController.Icon.album, TomomixController.Icon.attention), onDark(false), side)
            }
        }

        when (val s = m.screen) {
            is TomomixController.Screen.Game -> GameArrows(m, s.g, side)
            is TomomixController.Screen.Album -> Card(side * 0.92f, side * 0.66f) { AlbumView(m, s.page) }
            is TomomixController.Screen.Food -> Card(side * 0.8f, side * 0.56f) {
                ChoiceMenu(listOf("tomo-meal-1" to tr(R.string.meal), "tomo-snack-1" to tr(R.string.snack)), s.choice, side) { m.tapFood(it == 1) }
            }
            is TomomixController.Screen.Lights -> Card(side * 0.8f, side * 0.56f) {
                ChoiceMenu(listOf("tomo-light-on" to tr(R.string.tomo_light_on), "tomo-light-off" to tr(R.string.tomo_light_off)), s.choice, side) { m.tapLights(it == 0) }
            }
            TomomixController.Screen.Status -> Card(side * 0.8f, side * 0.56f) { StatusView(m.brain, m.petName ?: "", side) }
            is TomomixController.Screen.NewStar -> Card(side * 0.8f, side * 0.56f) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, modifier = Modifier.fillMaxSize()) {
                    Text(tr(R.string.catch_a_new_star), style = tomoStyle(17f), color = INK)
                    // What happens, in the panel itself rather than a caption behind it.
                    Text(m.newStarText, style = tomoStyle(12f), color = INK, textAlign = TextAlign.Center, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp))
                    Spacer(Modifier.height(4.dp))
                    YesNo(s.choice, side) { m.tapNewStarAnswer(it == 0) }
                }
            }
            TomomixController.Screen.Main -> {}
        }

        AnimatedVisibility(m.prompt != null, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
            val p = m.prompt ?: TomomixController.Prompt.petName
            NamePrompt(p, side) { name -> if (p == TomomixController.Prompt.playerName) m.answerPlayerName(name) else m.answerPetName(name) }
        }
        m.welcomePage?.let { page ->
            Box(Modifier.align(Alignment.Center).clickable(remember { MutableInteractionSource() }, null) { m.nextWelcomePage() }) {
                Card(side * 0.84f, side * 0.56f) { WelcomeCard(page, m.welcomeName, side) }
            }
        }
        if (m.paused) Box(Modifier.align(Alignment.Center)) { PausedBadge() }
    }
}

@Composable
private fun IconRow(m: TomomixController, icons: List<TomomixController.Icon>, onDark: Boolean, side: Dp) {
    // Twice a second, so a stuck player's needed icon can blink (only this row redraws).
    val tick by produceState(0L) { while (true) { value = System.currentTimeMillis() / 500; kotlinx.coroutines.delay(500) } }
    val blink = if (tick % 2 == 0L) m.suggestedIcon else null
    Row(Modifier.fillMaxWidth().height(side * 0.16f).padding(horizontal = side * 0.04f)) {
        for (icon in icons) {
            val lit = (if (icon == TomomixController.Icon.attention) m.brain.attention else m.cursor == icon) || icon == blink
            val available = icon != TomomixController.Icon.star || m.canCatchNewStar
            val color = if (onDark) Color.White else ROOM_INK
            val res = TomoArt.id(iconArt(icon))
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .semantics {
                        contentDescription = icon.hintName
                        if (icon != TomomixController.Icon.attention) role = Role.Button
                        selected = lit && icon != blink
                        m.iconValue(icon).takeIf { it.isNotEmpty() }?.let { stateDescription = it }
                    }
                    .clickable(remember { MutableInteractionSource() }, null) { m.tapIcon(icon) },
                contentAlignment = Alignment.Center,
            ) {
                if (res != 0) Image(painterResource(res), null, colorFilter = ColorFilter.tint(color),
                    modifier = Modifier.size(side * 0.1f).alpha(if (lit) 1f else if (available) 0.28f else 0.12f))
            }
        }
    }
}

/** The welcome after naming a first tomomix: three short pages on its care. */
@Composable
private fun WelcomeCard(page: Int, name: String, side: Dp) {
    val (icons, text) = when (page) {
        0 -> listOf(TomomixController.Icon.food, TomomixController.Icon.game) to tr(R.string.feed_x_and_play_together_to_fill_the_hea, name)
        1 -> listOf(TomomixController.Icon.clean, TomomixController.Icon.medicine) to tr(R.string.clean_up_the_poop_and_give_medicine_when, name)
        else -> listOf(TomomixController.Icon.light, TomomixController.Icon.attention) to tr(R.string.turn_off_the_light_at_bedtime_when_this, name)
    }
    Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            for (icon in icons) {
                val res = TomoArt.id(iconArt(icon))
                if (res != 0) Image(painterResource(res), null, colorFilter = ColorFilter.tint(INK), modifier = Modifier.size(side * 0.1f))
            }
        }
        Text(text, style = tomoStyle(15f), color = INK, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(TomomixController.welcomePages) { i ->
                Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(INK.copy(alpha = if (i == page) 0.8f else 0.2f)))
            }
        }
        Text(if (page + 1 < TomomixController.welcomePages) tr(R.string.tap_to_continue) else tr(R.string.tap_to_start),
            style = tomoStyle(12f), color = INK.copy(alpha = 0.6f))
    }
}

@Composable
private fun Card(w: Dp, h: Dp, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.size(w, h).clip(RoundedCornerShape(20.dp)).background(PANEL), contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun ChoiceMenu(options: List<Pair<String, String>>, selected: Int, side: Dp, onTap: (Int) -> Unit) {
    val k = side / 300.dp
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp * k), verticalAlignment = Alignment.CenterVertically) {
        options.forEachIndexed { i, (art, label) ->
            // Each option says its own word under it, below the selection
            // ring so the ring never runs through the word.
            Column(
                Modifier.width(96.dp * k).semantics { contentDescription = label; role = Role.Button; this.selected = i == selected }
                    .clickable(remember { MutableInteractionSource() }, null) { onTap(i) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(84.dp * k), contentAlignment = Alignment.Center) {
                    if (i == selected) TomoArt.item("tomo-selection")?.let {
                        Image(painterResource(TomoArt.id(it)), null, Modifier.size(100.dp * k))
                    }
                    TomoArt.item(art)?.let { Image(painterResource(TomoArt.id(it)), null, Modifier.size(62.dp * k)) }
                }
                Spacer(Modifier.height(10.dp * k))
                Text(label, style = tomoStyle(13f * k), color = INK)
            }
        }
    }
}

@Composable
private fun YesNo(selected: Int, side: Dp, onTap: (Int) -> Unit) {
    val k = side / 300.dp
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp * k)) {
        listOf(Icons.Rounded.Check to GREEN, Icons.Rounded.Close to RED).forEachIndexed { i, (icon, tint) ->
            Column(
                Modifier.width(96.dp * k).semantics { role = Role.Button; this.selected = i == selected }
                    .clickable(remember { MutableInteractionSource() }, null) { onTap(i) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(84.dp * k), contentAlignment = Alignment.Center) {
                    if (i == selected) TomoArt.item("tomo-selection")?.let { Image(painterResource(TomoArt.id(it)), null, Modifier.size(100.dp * k)) }
                    Icon(icon, null, tint = tint, modifier = Modifier.size(48.dp * k))
                }
                Spacer(Modifier.height(10.dp * k))
                Text(if (i == 0) tr(R.string.yes) else tr(R.string.no), style = tomoStyle(13f * k), color = INK)
            }
        }
    }
}

@Composable
private fun StatusView(brain: TomoBrain, name: String, side: Dp) {
    val stepColor = { s: Int -> when (s) { 0 -> RED; 1 -> Color(0xFFFFA322); 2 -> Color(0xFFFFEA60); else -> GREEN } }
    Column(Modifier.fillMaxSize().padding(horizontal = side * 0.06f, vertical = side * 0.02f),
        verticalArrangement = Arrangement.SpaceEvenly, horizontalAlignment = Alignment.CenterHorizontally) {
        if (name.isNotEmpty()) Text(name, style = tomoStyle(side.value * 0.085f), color = INK, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Column(verticalArrangement = Arrangement.spacedBy(side * 0.022f)) {
            Meter("tomo-meter-hunger", tr(R.string.hunger), brain.hunger, TomoRules.maxLevel, stepColor, side)
            Meter("tomo-meter-happy", tr(R.string.happiness), brain.happiness, TomoRules.maxLevel, stepColor, side)
            Meter("tomo-meter-discipline", tr(R.string.discipline), brain.discipline / TomoRules.disciplineStep, 100 / TomoRules.disciplineStep, { Color(0xFF5989A3) }, side)
        }
        Text("${brain.weight} kg, ${if (brain.ageYears == 1) tr(R.string.n_1_year_old) else tr(R.string.x_years_old, brain.ageYears)}",
            style = tomoStyle(15f), color = INK)
    }
}

@Composable
private fun Meter(art: String, label: String, level: Int, segments: Int, color: (Int) -> Color, side: Dp) {
    val value = tr(R.string.a11y_meter_value, level, segments)
    Row(Modifier.clearAndSetSemantics { contentDescription = label; stateDescription = value },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(side * 0.03f)) {
        TomoArt.item(art)?.let {
            Image(painterResource(TomoArt.id(it)), label, colorFilter = ColorFilter.tint(INK), modifier = Modifier.size(side * 0.1f))
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(if (segments > 5) side * 0.008f else side * 0.013f)) {
            repeat(segments) { i ->
                Box(Modifier.weight(1f).height(side * 0.043f).clip(RoundedCornerShape(side * 0.01f))
                    .background(if (i < level) color(i) else INK.copy(alpha = 0.12f)))
            }
        }
    }
}

@Composable
private fun GameArrows(m: TomomixController, g: TomomixController.GameState, side: Dp) {
    Row(Modifier.fillMaxSize()) {
        for (right in listOf(false, true)) {
            val lit = g.lit == right
            Box(
                Modifier.weight(1f).fillMaxHeight().semantics { role = Role.Button }
                    .clickable(remember { MutableInteractionSource() }, null) { m.tapGameSide(right) },
                contentAlignment = if (right) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                TomoArt.item("tomo-arrow")?.let {
                    Image(painterResource(TomoArt.id(it)), TomomixController.sideName(right),
                        modifier = Modifier.padding(horizontal = side * 0.1f).size(side * 0.17f)
                            .graphicsLayer { scaleX = (if (right) -1f else 1f) * (if (lit) 1.18f else 1f); scaleY = if (lit) 1.18f else 1f }
                            .alpha(if (lit) 1f else 0.6f))
                }
            }
        }
    }
}

@Composable
private fun AlbumView(m: TomomixController, page: Int) {
    val entries = m.albumEntries
    val missing = m.albumMissing
    val total = entries.size + missing.size
    val pages = albumPages(total)
    var removing by remember { mutableStateOf<TomomixAlbum.Entry?>(null) }
    removing?.let { e ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(tr(R.string.remove_x_from_the_album, e.name.ifEmpty { "Tomomix" })) },
            text = { Text(tr(R.string.this_can_t_be_undone)) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { m.removeFromAlbum(e); removing = null }) { Text(tr(R.string.remove_from_album)) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { removing = null }) { Text(tr(R.string.cancel)) } },
        )
    }
    Box(Modifier.fillMaxSize().pointerInput(page) {
        detectHorizontalDragGestures { change, drag ->
            if (kotlin.math.abs(drag) > 20) { change.consume(); val next = page + (if (drag < 0) 1 else -1); if (next in 0 until pages) m.turnAlbum(next) }
        }
    }) {
        if (total == 0) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(tr(R.string.no_one_here_yet), style = tomoStyle(17f), color = INK)
                Text(tr(R.string.every_tomomix_that_leaves_is_kept_here), style = tomoStyle(13f), color = INK.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp, 6.dp))
            }
        } else {
            val shown = (page * 4 until minOf(total, (page + 1) * 4)).toList()
            Column(Modifier.fillMaxSize().padding(top = 6.dp)) {
                for (row in shown.chunked(2)) Row(Modifier.weight(1f)) {
                    for (i in row) {
                        // Long-press: "Remove from the album?" (iOS: its context menu).
                        // Not the one that's still alive.
                        if (i == 0 && m.albumShowsAlive) AlbumCell(entries[i], Modifier.weight(1f), alive = true)
                        else if (i < entries.size) AlbumCell(entries[i], Modifier.weight(1f).pointerInput(entries[i].id) {
                            detectTapGestures(onLongPress = { removing = entries[i] })
                        })
                        else AlbumSilhouette(missing[i - entries.size], Modifier.weight(1f))
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
                if (pages > 1) Row(Modifier.fillMaxWidth().height(18.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    repeat(pages) { i -> Box(Modifier.padding(3.dp).size(6.dp).background(INK.copy(alpha = if (i == page) 0.8f else 0.2f), CircleShape)) }
                }
            }
        }
    }
}

/** One tomomix. One that's still [alive] has no badge and no last day yet. */
@Composable
private fun AlbumCell(e: TomomixAlbum.Entry, modifier: Modifier, alive: Boolean = false) {
    Row(modifier.fillMaxHeight().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp)) {
            TomoArt.imageName(e.character, TomoPose.idle, 1)?.let { Image(painterResource(TomoArt.id(it)), e.character.label, Modifier.fillMaxSize()) }
            if (alive) Unit
            else if (e.farewell == TomomixAlbum.Entry.Farewell.newStar) TomoArt.item("tomo-star-fallen")?.let {
                Image(painterResource(TomoArt.id(it)), null, Modifier.size(14.dp).align(Alignment.TopEnd))
            } else Icon(Icons.Rounded.DarkMode, null, tint = INK.copy(alpha = 0.35f), modifier = Modifier.size(14.dp).align(Alignment.TopEnd))
        }
        Column(Modifier.padding(start = 8.dp)) {
            Text(e.name.ifEmpty { "Tomomix" }, style = tomoStyle(15f), color = INK, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(tr(R.string.age_x, e.ageYears), style = tomoStyle(12f), color = INK.copy(alpha = 0.7f))
            Text(if (alive) "${albumDates(e.from, e.from)} –" else albumDates(e.from, e.to), style = tomoStyle(11f), color = INK.copy(alpha = 0.55f), maxLines = 2)
        }
    }
}

/** A form not collected yet: its drawing as a dark shape, no name. */
@Composable
private fun AlbumSilhouette(c: TomoCharacter, modifier: Modifier) {
    Row(modifier.fillMaxHeight().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp)) {
            TomoArt.imageName(c, TomoPose.idle, 1)?.let {
                Image(painterResource(TomoArt.id(it)), null, Modifier.fillMaxSize().alpha(0.18f),
                    colorFilter = ColorFilter.tint(Color.Black))
            }
        }
        Text("???", style = tomoStyle(16f), color = INK.copy(alpha = 0.3f), modifier = Modifier.padding(start = 8.dp))
    }
}

private fun albumDates(from: Long, to: Long): String {
    val f = DateFormat.getDateInstance(DateFormat.MEDIUM)
    val a = f.format(Date(from)); val b = f.format(Date(to))
    @Suppress("UNUSED_VARIABLE") val year = Calendar.getInstance().get(Calendar.YEAR)
    return if (a == b) a else "$a –\n$b"
}

@Composable
private fun NamePrompt(prompt: TomomixController.Prompt, side: Dp, onAnswer: (String?) -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(
        Modifier.width(side * 0.86f).offset(y = side * (if (prompt == TomomixController.Prompt.playerName) 0.1f else -0.14f))
            .clip(RoundedCornerShape(20.dp)).background(PANEL).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(if (prompt == TomomixController.Prompt.playerName) tr(R.string.your_name_4) else tr(R.string.name_your_baby), style = tomoStyle(17f), color = INK)
        OutlinedTextField(
            value = text, onValueChange = { text = it.take(TomomixController.maxNameLength) }, singleLine = true,
            placeholder = { Text(if (prompt == TomomixController.Prompt.playerName) tr(R.string.your_name_3) else tr(R.string.its_name)) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onAnswer(text.trim()) }),
            // Explicit, so the text never takes the dark theme's light color on a light panel.
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedTextColor = INK, unfocusedTextColor = INK, cursorColor = INK,
                focusedBorderColor = INK, unfocusedBorderColor = INK.copy(alpha = 0.4f),
                focusedPlaceholderColor = INK.copy(alpha = 0.45f), unfocusedPlaceholderColor = INK.copy(alpha = 0.45f),
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            ),
            modifier = Modifier.focusRequester(focus),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { onAnswer(null) }) { Text(tr(R.string.skip)) }
            Button(onClick = { onAnswer(text.trim()) }, enabled = text.isNotBlank()) { Text(tr(R.string.ok)) }
        }
    }
}
