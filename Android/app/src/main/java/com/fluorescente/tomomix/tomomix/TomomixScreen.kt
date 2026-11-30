package com.fluorescente.tomomix.tomomix

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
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

private val INK = Color(0xFF1D173C)
private val GREEN = Color(0xFF7BC188)
private val RED = Color(0xFFEC4646)

private fun iconArt(i: TomomixController.Icon) = when (i) {
    TomomixController.Icon.album -> "t7-icon-memory"
    else -> "tomo-icon-${i.name}"
}

private const val RETRO_PX = 128

/** Tomomix's whole screen, [side] square (iOS TomoScreen). */
@Composable
fun TomomixScreen(m: TomomixController, side: Dp) {
    val version by m.version.collectAsState()
    val renderer = remember { TomoSceneRenderer() }
    @Suppress("UNUSED_VARIABLE") val settingsTick by com.fluorescente.tomomix.data.Settings.changes.collectAsState()
    val retro = com.fluorescente.tomomix.data.Settings.tomoRetro
    val retroBitmap = remember { Bitmap.createBitmap(RETRO_PX, RETRO_PX, Bitmap.Config.ARGB_8888) }
    val sidePx = with(LocalDensity.current) { side.toPx() }
    var frameTime by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Lets the controller grab a picture for the widget and backups.
    LaunchedEffect(m, sidePx) {
        m.snapshot = { px ->
            val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            renderer.retro = false
            renderer.draw(android.graphics.Canvas(bmp), px.toFloat(), m, System.currentTimeMillis(), com.fluorescente.tomomix.data.Settings.tomoPaper)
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

    Box(Modifier.size(side).clip(RoundedCornerShape(side * 0.08f))) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(m) {
                detectTapGestures { p ->
                    if (m.paused) { m.tapScreen(); return@detectTapGestures }
                    if (m.waitingForStar) { m.catchPassingStar(); return@detectTapGestures }
                    val t = (m.frozenAt ?: System.currentTimeMillis()) / 1000.0
                    if (m.brain.phase == TomoBrain.Phase.alive && TomoSceneRenderer.petHit(m.brain, t, size.width.toFloat(), p.x, p.y) && m.tapPet()) return@detectTapGestures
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
        if (retro) com.fluorescente.tomomix.ui.LcdEffect(Modifier.fillMaxSize(), RETRO_PX)

        // Icons, top and bottom rows.
        if (!m.waitingForStar) {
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
                ChoiceMenu(listOf("tomo-meal-1" to "Meal", "tomo-snack-1" to "Snack"), s.choice, side) { m.tapFood(it == 1) }
            }
            is TomomixController.Screen.Lights -> Card(side * 0.8f, side * 0.56f) {
                ChoiceMenu(listOf("tomo-light-on" to "On", "tomo-light-off" to "Off"), s.choice, side) { m.tapLights(it == 0) }
            }
            TomomixController.Screen.Status -> Card(side * 0.8f, side * 0.56f) { StatusView(m.brain, m.petName ?: "", side) }
            is TomomixController.Screen.NewStar -> Card(side * 0.8f, side * 0.56f) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, modifier = Modifier.fillMaxSize()) {
                    Text("Catch a new star?", style = tomoStyle(17f), color = INK)
                    Spacer(Modifier.height(6.dp))
                    YesNo(s.choice, side) { m.tapNewStarAnswer(it == 0) }
                }
            }
            TomomixController.Screen.Main -> {}
        }

        AnimatedVisibility(m.prompt != null, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
            val p = m.prompt ?: TomomixController.Prompt.petName
            NamePrompt(p, side) { name -> if (p == TomomixController.Prompt.playerName) m.answerPlayerName(name) else m.answerPetName(name) }
        }
        if (m.paused) Box(Modifier.align(Alignment.Center)) { PausedBadge() }
    }
}

@Composable
private fun IconRow(m: TomomixController, icons: List<TomomixController.Icon>, onDark: Boolean, side: Dp) {
    Row(Modifier.fillMaxWidth().height(side * 0.16f).padding(horizontal = side * 0.04f)) {
        for (icon in icons) {
            val lit = if (icon == TomomixController.Icon.attention) m.brain.attention else m.cursor == icon
            val available = icon != TomomixController.Icon.star || m.canCatchNewStar
            val color = if (onDark) Color.White else INK
            val res = TomoArt.id(iconArt(icon))
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .semantics { contentDescription = icon.name }
                    .clickable(remember { MutableInteractionSource() }, null) { m.tapIcon(icon) },
                contentAlignment = Alignment.Center,
            ) {
                if (res != 0) Image(painterResource(res), null, colorFilter = ColorFilter.tint(color),
                    modifier = Modifier.size(side * 0.1f).alpha(if (lit) 1f else if (available) 0.28f else 0.12f))
            }
        }
    }
}

@Composable
private fun Card(w: Dp, h: Dp, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.size(w, h).clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = 0.86f)), contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun ChoiceMenu(options: List<Pair<String, String>>, selected: Int, side: Dp, onTap: (Int) -> Unit) {
    val k = side / 300.dp
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp * k), verticalAlignment = Alignment.CenterVertically) {
        options.forEachIndexed { i, (art, label) ->
            Box(
                Modifier.size(96.dp * k).semantics { contentDescription = label }
                    .clickable(remember { MutableInteractionSource() }, null) { onTap(i) },
                contentAlignment = Alignment.Center,
            ) {
                if (i == selected) TomoArt.item("tomo-selection")?.let {
                    Image(painterResource(TomoArt.id(it)), null, Modifier.size(112.dp * k))
                }
                TomoArt.item(art)?.let { Image(painterResource(TomoArt.id(it)), label, Modifier.size(92.dp * k)) }
            }
        }
    }
}

@Composable
private fun YesNo(selected: Int, side: Dp, onTap: (Int) -> Unit) {
    val k = side / 300.dp
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp * k)) {
        listOf(Icons.Rounded.Check to GREEN, Icons.Rounded.Close to RED).forEachIndexed { i, (icon, tint) ->
            Box(Modifier.size(96.dp * k).clickable(remember { MutableInteractionSource() }, null) { onTap(i) }, contentAlignment = Alignment.Center) {
                if (i == selected) TomoArt.item("tomo-selection")?.let { Image(painterResource(TomoArt.id(it)), null, Modifier.size(112.dp * k)) }
                Icon(icon, if (i == 0) "Yes" else "No", tint = tint, modifier = Modifier.size(54.dp * k))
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
            Meter("tomo-meter-hunger", "Hunger", brain.hunger, TomoRules.maxLevel, stepColor, side)
            Meter("tomo-meter-happy", "Happiness", brain.happiness, TomoRules.maxLevel, stepColor, side)
            Meter("tomo-meter-discipline", "Discipline", brain.discipline / TomoRules.disciplineStep, 100 / TomoRules.disciplineStep, { Color(0xFF5989A3) }, side)
        }
        Text("${brain.weight} kg, ${if (brain.ageYears == 1) "1 year old" else "${brain.ageYears} years old"}",
            style = tomoStyle(15f), color = INK)
    }
}

@Composable
private fun Meter(art: String, label: String, level: Int, segments: Int, color: (Int) -> Color, side: Dp) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(side * 0.03f)) {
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
                Modifier.weight(1f).fillMaxHeight().clickable(remember { MutableInteractionSource() }, null) { m.tapGameSide(right) },
                contentAlignment = if (right) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                TomoArt.item("tomo-arrow")?.let {
                    Image(painterResource(TomoArt.id(it)), if (right) "Right" else "Left",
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
    val pages = albumPages(entries.size)
    Box(Modifier.fillMaxSize().pointerInput(page) {
        detectHorizontalDragGestures { change, drag ->
            if (kotlin.math.abs(drag) > 20) { change.consume(); val next = page + (if (drag < 0) 1 else -1); if (next in 0 until pages) m.turnAlbum(next) }
        }
    }) {
        if (entries.isEmpty()) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("No one here yet", style = tomoStyle(17f), color = INK)
                Text("Every tomomix that leaves is kept here.", style = tomoStyle(13f), color = INK.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp, 6.dp))
            }
        } else {
            val shown = entries.drop(page * 4).take(4)
            Column(Modifier.fillMaxSize().padding(top = 6.dp)) {
                for (row in shown.chunked(2)) Row(Modifier.weight(1f)) {
                    for (e in row) AlbumCell(e, Modifier.weight(1f))
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
                if (pages > 1) Row(Modifier.fillMaxWidth().height(18.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    repeat(pages) { i -> Box(Modifier.padding(3.dp).size(6.dp).background(INK.copy(alpha = if (i == page) 0.8f else 0.2f), CircleShape)) }
                }
            }
        }
    }
}

@Composable
private fun AlbumCell(e: TomomixAlbum.Entry, modifier: Modifier) {
    Row(modifier.fillMaxHeight().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp)) {
            TomoArt.imageName(e.character, TomoPose.idle, 1)?.let { Image(painterResource(TomoArt.id(it)), e.character.label, Modifier.fillMaxSize()) }
            if (e.farewell == TomomixAlbum.Entry.Farewell.newStar) TomoArt.item("tomo-star-fallen")?.let {
                Image(painterResource(TomoArt.id(it)), null, Modifier.size(14.dp).align(Alignment.TopEnd))
            } else Icon(Icons.Rounded.DarkMode, null, tint = INK.copy(alpha = 0.35f), modifier = Modifier.size(14.dp).align(Alignment.TopEnd))
        }
        Column(Modifier.padding(start = 8.dp)) {
            Text(e.name.ifEmpty { "Tomomix" }, style = tomoStyle(15f), color = INK, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Age ${e.ageYears}", style = tomoStyle(12f), color = INK.copy(alpha = 0.7f))
            Text(albumDates(e.from, e.to), style = tomoStyle(11f), color = INK.copy(alpha = 0.55f), maxLines = 2)
        }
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
            .clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = 0.94f)).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(if (prompt == TomomixController.Prompt.playerName) "Your name?" else "Name your baby", style = tomoStyle(17f), color = INK)
        OutlinedTextField(
            value = text, onValueChange = { text = it.take(TomomixController.maxNameLength) }, singleLine = true,
            placeholder = { Text(if (prompt == TomomixController.Prompt.playerName) "Your name" else "Its name") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onAnswer(text.trim()) }),
            modifier = Modifier.focusRequester(focus),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { onAnswer(null) }) { Text("Skip") }
            Button(onClick = { onAnswer(text.trim()) }, enabled = text.isNotBlank()) { Text("OK") }
        }
    }
}
