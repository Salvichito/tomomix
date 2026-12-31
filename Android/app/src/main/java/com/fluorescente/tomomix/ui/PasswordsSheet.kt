package com.fluorescente.tomomix.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.NativeEngine
import com.fluorescente.tomomix.core.TamaController
import com.fluorescente.tomomix.core.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Settings → Passwords (Connection V3): what the toy's Password menu gives,
 * each with the password for its own user name. Tamagotchi Town made these
 * until it closed; how they work is in ios_v3_compat.c. Tapping one has the
 * toy type it, over its own buttons (port of the iOS PasswordsView).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PasswordsSheet(c: TamaController, onDismiss: () -> Unit, onChosen: () -> Unit) {
    val state by c.state.collectAsState()
    val connected = state.linkPeer != null
    var shown by remember { mutableStateOf<V3Passwords.Shown?>(null) }
    // The toy runs on behind Settings: its name and what it has can change.
    LaunchedEffect(c) {
        while (true) {
            shown = withContext(Dispatchers.IO) { c.v3Eeprom()?.let { V3Passwords.look(it) } }
            delay(1000)
        }
    }
    ModalBottomSheet(onDismiss, sheetState = rememberFullSheetState()) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text(tr(R.string.pw_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                Text(tr(R.string.pw_how, c.device.title), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
                Note(tr(if (connected) R.string.pw_link else R.string.pw_busy))
            }
            val now = shown
            if (now == null) item { Note(tr(R.string.catching_up)) }
            else {
                fun choose(code: String) { c.typePassword(code); onChosen() }
                item {
                    Heading(tr(R.string.pw_souvenirs), tr(R.string.x_of_x, now.collected.size, V3Passwords.souvenirs.size))
                    Note(tr(R.string.pw_souvenirs_note, now.userName))
                }
                items(V3Passwords.souvenirs, key = { it.id }) { PasswordRow(it, now.codes[it.id].orEmpty(), it.id in now.collected, !connected, ::choose) }
                item { Heading(tr(R.string.pw_shop)); Note(tr(R.string.pw_shop_note)) }
                items(V3Passwords.shopItems, key = { it.id }) { PasswordRow(it, now.codes[it.id].orEmpty(), false, !connected, ::choose) }
                item { Heading(tr(R.string.pw_secret)); Note(tr(R.string.pw_secret_note)) }
                items(V3Passwords.secrets, key = { it.second }) { PasswordRow(it.first, it.second, false, !connected, ::choose) }
            }
        }
    }
}

@Composable
private fun Heading(text: String, count: String? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        if (count != null) Text(count, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))

@Composable
private fun PasswordRow(item: V3Passwords.Item, code: String, collected: Boolean, enabled: Boolean, onChoose: (String) -> Unit) = TomoListItem(
    headlineContent = { Text(tr(item.name)) },
    supportingContent = { Text("${code.take(5)} ${code.drop(5)}") },
    trailingContent = when {
        collected -> ({ Icon(Icons.Rounded.Check, tr(R.string.pw_have), tint = MaterialTheme.colorScheme.primary) })
        item.price > 0 -> ({ Text("${item.price} P") })
        else -> null
    },
    modifier = Modifier.clickable(enabled = enabled && code.length == 10) { onChoose(code) },
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
)

object V3Passwords {
    class Item(val id: Int, val price: Int, val name: Int)
    /** One look at the toy's EEPROM: its user name, a password for each item, the souvenirs it has. */
    class Shown(val userName: String, val codes: Map<Int, String>, val collected: Set<Int>)

    fun look(eeprom: ByteArray): Shown? {
        if (eeprom.size < 0x400) return null
        val name = (0x3F0..0x3F4).map { LETTERS.getOrElse((eeprom[it].toInt() and 0xFF) - 0x51) { ' ' } }.joinToString("").trim()
        val codes = (souvenirs + shopItems).associate { it.id to NativeEngine.v3Password(eeprom, it.id).orEmpty() }
        val has = souvenirs.map { it.id }.filter { id -> (eeprom[0x340 + (id - 0x80) / 8].toInt() shr ((id - 0x80) % 8)) and 1 == 1 }.toSet()
        return Shown(name.ifEmpty { "—" }, codes, has)
    }

    /** The owner's letters from code 0x51 on (ios_v3.h). */
    private const val LETTERS = "ABCDEFGHIJ!?KLMNOPQRSTUVWXYZ"

    /** Two passwords written into the game itself, the same for everyone. */
    val secrets = listOf(Item(0x05, 0, R.string.pw_pen) to "6353286367", Item(0x6A, 0, R.string.pw_mystery) to "3247991490")

    val souvenirs = listOf(
        Item(0x80, 0, R.string.pw_80), // Passport
        Item(0x81, 0, R.string.pw_81), // Silver Key
        Item(0x82, 0, R.string.pw_82), // Gold Key
        Item(0x83, 0, R.string.pw_83), // Map
        Item(0x84, 0, R.string.pw_84), // Textbook
        Item(0x85, 0, R.string.pw_85), // Computer
        Item(0x86, 0, R.string.pw_86), // Medal
        Item(0x87, 0, R.string.pw_87), // Cell Phone
        Item(0x88, 0, R.string.pw_88), // Bicycle
        Item(0x89, 0, R.string.pw_89), // Skis
        Item(0x8A, 0, R.string.pw_8a), // Palm Tree
        Item(0x8B, 0, R.string.pw_8b), // Surfboard
        Item(0x8C, 0, R.string.pw_8c), // Panda
        Item(0x8D, 0, R.string.pw_8d), // Maracas
        Item(0x8E, 0, R.string.pw_8e), // Ring
        Item(0x8F, 0, R.string.pw_8f), // Cape
        Item(0x90, 0, R.string.pw_90), // Crown
        Item(0x91, 0, R.string.pw_91), // Skateboard
        Item(0x92, 0, R.string.pw_92), // Balloons
        Item(0x93, 0, R.string.pw_93), // Baseball Cap
        Item(0x94, 0, R.string.pw_94), // Teddy Bear
        Item(0x95, 0, R.string.pw_95), // Golden Tamagotchi
        Item(0x96, 0, R.string.pw_96), // Rare CD
        Item(0x97, 0, R.string.pw_97), // Rare Shoes
        Item(0x98, 0, R.string.pw_98), // Poster 1
        Item(0x99, 0, R.string.pw_99), // Poster 2
        Item(0x9A, 0, R.string.pw_9a), // Poster 3
        Item(0x9B, 0, R.string.pw_9b), // Bandai Badge
        Item(0x9C, 0, R.string.pw_9c), // Microphone
        Item(0x9D, 0, R.string.pw_9d), // Suitcase
        Item(0x9E, 0, R.string.pw_9e), // Trophy
        Item(0x9F, 0, R.string.pw_9f), // Painting
    )

    /** Names and prices as the game shows them; food has no name there. */
    val shopItems = listOf(
        Item(0x00, 200, R.string.pw_00), // Ball
        Item(0x01, 110, R.string.pw_01), // Pencil
        Item(0x02, 1000, R.string.pw_02), // Wig
        Item(0x03, 800, R.string.pw_03), // Sunglasses
        Item(0x04, 1000, R.string.pw_04), // RC Car
        Item(0x06, 600, R.string.pw_06), // Weights
        Item(0x07, 1500, R.string.pw_07), // RC Toy
        Item(0x09, 500, R.string.pw_09), // Bow
        Item(0x0A, 100, R.string.pw_0a), // Darts
        Item(0x0B, 800, R.string.pw_0b), // Building Blocks
        Item(0x0C, 700, R.string.pw_0c), // Cap
        Item(0x0D, 700, R.string.pw_0d), // Bow Tie
        Item(0x0E, 1000, R.string.pw_0e), // Wings
        Item(0x22, 3000, R.string.pw_22), // Mirror
        Item(0x23, 80, R.string.pw_23), // Make-up
        Item(0x24, 1400, R.string.pw_24), // Boom Box
        Item(0x2B, 500, R.string.pw_2b), // Music Disc
        Item(0x2D, 1000, R.string.pw_2d), // Shirt
        Item(0x31, 1900, R.string.pw_31), // Shoes
        Item(0x40, 1400, R.string.pw_40), // Doll
        Item(0x41, 500, R.string.pw_41), // Umbrella
        Item(0x43, 1800, R.string.pw_43), // Roller Skates
        Item(0x44, 1400, R.string.pw_44), // Action Figure
        Item(0x47, 1800, R.string.pw_47), // Trumpet
        Item(0x48, 1600, R.string.pw_48), // Drum
        Item(0x49, 5500, R.string.pw_49), // Throne
        Item(0x4A, 1500, R.string.pw_4a), // Music Player
        Item(0x4D, 5000, R.string.pw_4d), // TV
        Item(0x15, 200, R.string.pw_15), // Omelet
        Item(0x1D, 180, R.string.pw_1d), // Hamburger
        Item(0x58, 150, R.string.pw_58), // Hot Dog
        Item(0x56, 150, R.string.pw_56), // Taco
        Item(0x29, 160, R.string.pw_29), // Sandwich
        Item(0x5D, 200, R.string.pw_5d), // Spaghetti
        Item(0x27, 200, R.string.pw_27), // Drumstick
        Item(0x21, 180, R.string.pw_21), // Kebab
        Item(0x57, 110, R.string.pw_57), // Corn Dog
        Item(0x2F, 180, R.string.pw_2f), // Rice Bowl
        Item(0x68, 100, R.string.pw_68), // Stew
        Item(0x67, 600, R.string.pw_67), // Roast Turkey
        Item(0x2C, 90, R.string.pw_2c), // Fish
        Item(0x5F, 80, R.string.pw_5f), // Corn
        Item(0x33, 100, R.string.pw_33), // Cheese
        Item(0x37, 140, R.string.pw_37), // Pie
        Item(0x17, 80, R.string.pw_17), // Milk
        Item(0x1E, 80, R.string.pw_1e), // French Fries
        Item(0x5A, 90, R.string.pw_5a), // Popcorn
        Item(0x3B, 110, R.string.pw_3b), // Donut
        Item(0x20, 120, R.string.pw_20), // Roll Cake
        Item(0x25, 120, R.string.pw_25), // Cupcake
        Item(0x2A, 150, R.string.pw_2a), // Cake
        Item(0x2E, 150, R.string.pw_2e), // Chocolate Cake
        Item(0x65, 150, R.string.pw_65), // Cookie
        Item(0x64, 150, R.string.pw_64), // Chocolate Heart
        Item(0x28, 120, R.string.pw_28), // Ice Cream
        Item(0x16, 130, R.string.pw_16), // Sundae
        Item(0x38, 100, R.string.pw_38), // Ice Pop
        Item(0x26, 80, R.string.pw_26), // Fruit Punch
        Item(0x4F, 120, R.string.pw_4f), // Soda
        Item(0x34, 130, R.string.pw_34), // Energy Drink
        Item(0x1A, 130, R.string.pw_1a), // Bananas
        Item(0x1B, 90, R.string.pw_1b), // Cherries
        Item(0x63, 160, R.string.pw_63), // Grapes
        Item(0x5C, 140, R.string.pw_5c), // Pineapple
        Item(0x5B, 70, R.string.pw_5b), // Pear
        Item(0x60, 500, R.string.pw_60), // Melon
    )
}
