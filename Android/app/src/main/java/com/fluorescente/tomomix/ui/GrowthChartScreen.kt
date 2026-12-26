package com.fluorescente.tomomix.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import com.fluorescente.tomomix.tomomix.InkBox
import com.fluorescente.tomomix.tomomix.TomoArt
import com.fluorescente.tomomix.tomomix.TomoCareSettings
import com.fluorescente.tomomix.tomomix.TomoCharacter
import com.fluorescente.tomomix.tomomix.TomoPose
import com.fluorescente.tomomix.tomomix.TomoRules
import kotlin.math.roundToInt

private val adultTiers = listOf(
    listOf(TomoCharacter.adult1A, TomoCharacter.adult1B, TomoCharacter.adult1C, TomoCharacter.adult1D),
    listOf(TomoCharacter.adult2A, TomoCharacter.adult2B, TomoCharacter.adult2C, TomoCharacter.adult2D),
    listOf(TomoCharacter.adult3A, TomoCharacter.adult3B, TomoCharacter.adult3C, TomoCharacter.adult3D),
)

/** The mistake counts that fit a rule, as "0", "3–5" or "6+". */
private fun counts(fits: (Int) -> Boolean): String {
    val all = (0..TomoRules.mistakeCap).filter(fits)
    if (all.isEmpty()) return ""
    val low = all.first(); val high = all.last()
    return when (high) { TomoRules.mistakeCap -> "$low+"; low -> "$low"; else -> "$low–$high" }
}

/**
 * Tomomix Settings > Growth Chart (iOS TomoGrowthChartView): every character
 * and how to get it, as dark shapes until each is tapped. The mistake counts
 * are read from TomoRules, so the chart always matches how the tomomix grows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GrowthChartScreen(onBack: () -> Unit) {
    var revealed by remember { mutableStateOf(TomoCareSettings.chartRevealed) }
    fun save(now: Set<String>) { revealed = now; TomoCareSettings.chartRevealed = now }
    val everyone = TomoCharacter.entries.map { it.name }.toSet()
    val tap = { c: TomoCharacter -> save(if (c.name in revealed) revealed - c.name else revealed + c.name) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            TopAppBar(
                title = { Text(tr(R.string.growth_chart)) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.back)) } },
                actions = {
                    val all = revealed.containsAll(everyone)
                    TextButton({ save(if (all) emptySet() else everyone) }) {
                        Text(tr(if (all) R.string.hide_all else R.string.reveal_all))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Note(tr(R.string.tap_a_silhouette)) }

            item { Heading(tr(R.string.baby)) }
            item { Card { Characters(listOf(TomoCharacter.baby), null, revealed, tap) { null } } }
            item { Note(tr(R.string.chart_baby_time)) }

            item { Heading(tr(R.string.stage_child)) }
            item {
                Card {
                    Characters(listOf(TomoCharacter.childGood, TomoCharacter.childBad), tr(R.string.care_mistakes_baby), revealed, tap) { c ->
                        counts { TomoRules.child(it) == c }
                    }
                }
            }
            item { Note(tr(R.string.chart_child_time)) }

            item { Heading(tr(R.string.stage_teen)) }
            item {
                Card {
                    Characters(listOf(TomoCharacter.teenExcellent, TomoCharacter.teenGood, TomoCharacter.teenBad),
                        tr(R.string.care_mistakes_child), revealed, tap) { c -> counts { TomoRules.teen(it) == c } }
                }
            }
            item { Note(tr(R.string.chart_teen_time)) }

            item { Heading(tr(R.string.stage_adult)) }
            items(adultTiers) { tier ->
                // The fewest care mistakes that lead to this group of adults.
                val care = (0..TomoRules.mistakeCap).first { TomoRules.adult(it, 0) in tier }
                Card {
                    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).semantics(mergeDescendants = true) {},
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(tr(R.string.care_mistakes_teen), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Badge(counts { TomoRules.adult(it, 0) in tier })
                    }
                    Characters(tier, tr(R.string.discipline_mistakes_teen), revealed, tap) { c ->
                        counts { TomoRules.adult(care, it) == c }
                    }
                }
            }

            item { Heading(tr(R.string.how_it_works)) }
            item {
                Card {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        listOf(
                            tr(R.string.chart_any_child),
                            tr(R.string.chart_care_mistake, TomoCareSettings.paced(TomoRules.careDeadline), TomoRules.bedtimeDeadline),
                            tr(R.string.chart_discipline_mistake, TomoCareSettings.paced(TomoRules.disciplineDeadline)),
                            tr(R.string.chart_never_asleep),
                        ).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp).semantics { heading() })
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp))
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = if (isAppDark()) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
private fun Badge(text: String) {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}

/** Characters side by side, each over the mistakes it takes, and under them what's being counted. */
@Composable
private fun Characters(
    list: List<TomoCharacter>, needs: String?, revealed: Set<String>,
    onTap: (TomoCharacter) -> Unit, count: (TomoCharacter) -> String?,
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            list.forEach { c ->
                val shown = c.name in revealed
                val n = count(c)
                val spoken = if (needs == null) c.label else "${c.label}, $needs: $n"
                val hidden = tr(R.string.hidden_character)
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { onTap(c) }.padding(vertical = 4.dp)
                        .clearAndSetSemantics {
                            contentDescription = spoken
                            role = Role.Button
                            if (!shown) stateDescription = hidden
                            onClick { onTap(c); true }
                        },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Picture(c, shown)
                    Text(c.label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                    if (n != null) Badge(n)
                }
            }
        }
        if (needs != null) Text(needs, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center)
    }
}

/** Its happy drawing, or the same drawing as one flat shape. Zoomed so the drawing itself (not its empty square) fills the spot. */
@Composable
private fun Picture(c: TomoCharacter, shown: Boolean) {
    val side = 64.dp
    val name = remember(c) { TomoArt.imageName(c, TomoPose.happy, 1) } ?: return
    val box = remember(name) { TomoArt.inkBounds(name) ?: InkBox(0.2f, 0.2f, 0.6f, 0.6f) }
    val zoomed = side / maxOf(box.width, box.height, 0.1f)
    val px = with(LocalDensity.current) { zoomed.toPx() }.roundToInt()
    val shape = MaterialTheme.colorScheme.outline.toArgb()
    val art = remember(name, px, shown, shape) { TomoArt.raster(name, px, px, if (shown) null else shape)?.asImageBitmap() }
    Box(Modifier.size(side), contentAlignment = Alignment.Center) {
        if (art != null) Image(art, null, Modifier.offset(zoomed * (0.5f - box.midX), zoomed * (0.5f - box.midY)).requiredSize(zoomed))
    }
}
