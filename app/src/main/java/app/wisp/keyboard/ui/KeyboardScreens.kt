package app.wisp.keyboard.ui

import app.wisp.keyboard.kbd.Icons
import app.wisp.keyboard.rewrite.RewriteSettings
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import app.wisp.keyboard.style.KeyboardStyle
import app.wisp.keyboard.style.PhotoBackground
import app.wisp.keyboard.style.Theme
import app.wisp.keyboard.style.ThemeGroups
import app.wisp.keyboard.style.ThemePickerEntry
import app.wisp.keyboard.style.Themes
import androidx.compose.material3.AlertDialog

/** The style being edited. Every change is saved at once and shown in the preview at once. */
@Composable
private fun rememberEditableStyle(): Pair<KeyboardStyle, ((KeyboardStyle) -> KeyboardStyle) -> Unit> {
    val context = LocalContext.current
    var style by remember { mutableStateOf(KeyboardStyle.load(context)) }
    return style to { change -> style = change(style).also { it.save(context) } }
}

@Composable
private fun PreviewAnd(modifier: Modifier, style: KeyboardStyle, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier) {
        KeyboardPreview(style)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun LookScreen(modifier: Modifier = Modifier) {
    val (style, edit) = rememberEditableStyle()
    val context = LocalContext.current
    PreviewAnd(modifier, style) {
        Section("App appearance", Icons.Icon.MOON) {
            var mode by remember { mutableStateOf(AppAppearance.current(context)) }
            ChoiceRow("The settings app", AppAppearance.options, mode) { mode = it; AppAppearance.set(context, it) }
        }
        Section("Theme", Icons.Icon.THEME) {
            ChoiceRow("Keyboard colours", listOf("system" to "System", "light" to "Light", "dark" to "Dark"), style.colors) { v -> edit { it.copy(colors = v) } }
            Text("Themes that come with both a light and a dark look switch between them here; the other themes keep their one look.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // Equal-width columns that fill the card, as many as fit at about 150 dp each.
            var openGroup by remember { mutableStateOf<ThemePickerEntry?>(null) }
            val entries = ThemeGroups.entries(Themes.all(context, style.wantsDark(context)), style.activeTheme)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = maxOf(2, (maxWidth / 150.dp).toInt())
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (row in entries.chunked(columns)) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (entry in row) {
                            val selected = entry.members.any { it.id == style.activeTheme }
                            val favorite = entry.members.any { it.id in style.favorites }
                            val label = if (entry.isGrouped && selected) {
                                "${entry.name} · ${ThemeGroups.variantLabel(style.activeTheme) ?: entry.primary.name}"
                            } else {
                                entry.name
                            }
                            val badge = if (entry.isGrouped) "${entry.members.size} looks" else null
                            ThemeCard(
                                t = entry.primary,
                                label = label,
                                badge = badge,
                                selected = selected,
                                favorite = favorite,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                onFavorite = {
                                    edit { s ->
                                        val targetId = entry.primary.id
                                        val f = if (favorite) s.favorites - entry.members.map { it.id }.toSet() else s.favorites + targetId
                                        s.copy(favorites = f, shuffle = if (f.size < 2) "off" else s.shuffle)
                                    }
                                },
                            ) {
                                if (entry.isGrouped) openGroup = entry else edit { it.copy(theme = entry.primary.id, shuffle = "off") }
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            openGroup?.let { group ->
                ThemeVariantDialog(
                    entry = group,
                    activeThemeId = style.activeTheme,
                    onPick = { chosen ->
                        edit { it.copy(theme = chosen.id, shuffle = "off") }
                        openGroup = null
                    },
                    onDismiss = { openGroup = null },
                )
            }
            ChoiceRow("Shuffle my favourites", listOf("off" to "Off", "daily" to "Every day", "weekly" to "Every week"), style.shuffle) { v -> edit { it.copy(shuffle = if (style.favorites.size < 2) "off" else v) } }
            Text(
                when {
                    style.favorites.size < 2 -> "Tap the heart on two or more themes to make them favourites, then Wisp can change between them by itself."
                    style.shuffle == "off" -> "${style.favorites.size} favourites. Turn shuffle on and the keyboard changes theme among them. Picking a theme yourself turns shuffle off."
                    else -> "Today: ${Themes.get(context, style.activeTheme, style.wantsDark(context)).name}. It changes ${if (style.shuffle == "weekly") "every Monday" else "every day"}, among your ${style.favorites.size} favourites."
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val current = Themes.get(context, style.activeTheme, style.wantsDark(context))
            if (current.dynamic && KeyboardStyle.DYNAMIC_AVAILABLE) SwitchRow("Colour from wallpaper", "Material You colours from your wallpaper", style.wallpaperColours) { v -> edit { it.copy(wallpaperColours = v) } }
        }
        Section("Photo background", Icons.Icon.IMAGE) {
            val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
                if (uri != null) PhotoBackground.import(context, uri)?.let { path -> edit { it.copy(photo = path) } }
            }
            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Button(onClick = { picker.launch("image/*") }) { Text(if (style.photo.isEmpty()) "Choose a photo" else "Change photo") }
                if (style.photo.isNotEmpty()) androidx.compose.material3.OutlinedButton(onClick = { PhotoBackground.file(context).delete(); edit { it.copy(photo = "") } }) { Text("Remove") }
            }
            if (style.photo.isNotEmpty()) SliderRow("Dimming", style.photoDim, 0..80, "%") { v -> edit { it.copy(photoDim = v) } }
        }
        Section("Fine-tune", Icons.Icon.SLIDERS) {
            if (Themes.get(context, style.activeTheme, style.wantsDark(context)).art != null) ChoiceRow("Space-bar art", listOf("off" to "Off", "still" to "Still", "subtle" to "Subtle", "full" to "Full"), style.spaceArt) { v -> edit { it.copy(spaceArt = v) } }
            SwitchRow("Key borders", checked = style.keyBorders) { v -> edit { it.copy(keyBorders = v) } }
            SwitchRow("Key hints", "The small symbol on each key, typed with a long press", style.keyHints) { v -> edit { it.copy(keyHints = v) } }
        }
        Section("Swipe trail", Icons.Icon.SWIPE) {
            SwitchRow("Show the trail while swiping", checked = style.trailOn) { v -> edit { it.copy(trailOn = v) } }
            if (style.trailOn) {
                val options = listOf("accent" to Color(style.trailColorInt(context).let { if (style.trailColor == "accent") it else style.themeFor(context).accent.base() })) + KeyboardStyle.ACCENTS.map { (n, c) -> n to Color(c) }
                ColorSwatches(options, style.trailColor) { v -> edit { it.copy(trailColor = v) } }
                SliderRow("Thickness", style.trailWidthDp, 2..12, " dp") { v -> edit { it.copy(trailWidthDp = v) } }
            }
        }
    }
}

/** A theme's real look (see [ThemeThumbnail]), with the name under it and a ring when it is the one in use. */
@Composable
private fun ThemeCard(
    t: Theme,
    label: String = t.name,
    badge: String? = null,
    selected: Boolean,
    favorite: Boolean,
    modifier: Modifier = Modifier,
    onFavorite: () -> Unit,
    onClick: () -> Unit,
) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1.75f)
                .clip(RoundedCornerShape(12.dp))
                .border(
                    if (selected) 2.5.dp else 1.dp,
                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(12.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            ThemeThumbnail(t.id, t.dark)
            if (badge != null) {
                Text(
                    badge,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x99000000))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
            // The heart marks a favourite (the themes shuffle picks from).
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(28.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0x73000000))
                    .clickable(onClickLabel = if (favorite) "Remove from favourites" else "Add to favourites", onClick = onFavorite),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (favorite) "♥" else "♡", color = if (favorite) Color(0xFFFF5C7A) else Color.White, style = MaterialTheme.typography.labelLarge)
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
        )
    }
}

@Composable
private fun ThemeVariantDialog(
    entry: ThemePickerEntry,
    activeThemeId: String,
    onPick: (Theme) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(entry.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (member in entry.members) {
                    val isCurrent = member.id == activeThemeId
                    val variantName = ThemeGroups.variantLabel(member.id) ?: member.name
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .border(
                                if (isCurrent) 2.dp else 1.dp,
                                if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(12.dp),
                            )
                            .clickable { onPick(member) }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            Modifier
                                .width(92.dp)
                                .aspectRatio(1.75f)
                                .clip(RoundedCornerShape(8.dp)),
                        ) {
                            ThemeThumbnail(member.id, member.dark)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(variantName, style = MaterialTheme.typography.titleSmall)
                            if (isCurrent) {
                                Text("Active", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
fun SizeScreen(modifier: Modifier = Modifier) {
    val (style, edit) = rememberEditableStyle()
    PreviewAnd(modifier, style) {
        Section("Size and position", Icons.Icon.CROP) {
            Text("Resize, raise, one-handed, floating and split are set on the keyboard itself: open the keyboard and tap the resize button on its toolbar.", style = MaterialTheme.typography.bodyMedium)
        }
        Section("Keys", Icons.Icon.KEYBOARD) {
            SliderRow("Space between keys", style.gap, 40..200) { v -> edit { it.copy(gap = v) } }
            SwitchRow("Number row", "Digits above the letters", style.numberRow) { v -> edit { it.copy(numberRow = v) } }
        }
    }
}

@Composable
fun FeedbackScreen(modifier: Modifier = Modifier) {
    val (style, edit) = rememberEditableStyle()
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section("Feedback", Icons.Icon.VIBRATE) {
            ChoiceRow("Vibration on key press", listOf("off" to "Off", "system" to "System", "custom" to "Custom"), style.haptic) { v -> edit { it.copy(haptic = v) } }
            if (style.haptic == "custom") SliderRow("Vibration strength", style.hapticLevel, 1..100) { v -> edit { it.copy(hapticLevel = v) } }
            // Every tap on a sound, and every move of the volume, plays it, so the choice is made by ear.
            val context = LocalContext.current
            val sample = remember { app.wisp.keyboard.kbd.KeySound(context) }
            DisposableEffect(Unit) { onDispose { sample.release() } }
            ChoiceRow("Key sound", listOf("off" to "Off") + app.wisp.keyboard.kbd.KeySound.CHOICES, style.sound) { v -> edit { it.copy(sound = v) }; sample.play(v, style.soundVolume, 'a'.code, whenReady = true) }
            if (style.sound != "off") SliderRow("Volume", style.soundVolume.coerceAtMost(if (style.sound == "system") 100 else 300), 5..(if (style.sound == "system") 100 else 300)) { v -> edit { it.copy(soundVolume = v) }; sample.play(style.sound, v, 'a'.code, whenReady = true) }
            if (style.sound != "off") Text("Tap a sound again to hear it. Above 100% is a boost (not for the System click, which follows the phone). Silent in password fields and when the phone is on silent.", style = MaterialTheme.typography.bodySmall)
        }
        Text("Try it: open any text field and type.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun TypingScreen(modifier: Modifier = Modifier) {
    val (style, edit) = rememberEditableStyle()
    PreviewAnd(modifier, style) {
        Section("Swiping and gestures", Icons.Icon.SWIPE) {
            SwitchRow("Glide typing", "Draw a path across the letters to type a word", style.glide) { v -> edit { it.copy(glide = v) } }
            SwitchRow("Swipe to delete words", "Swipe left from the backspace key", style.wordSwipe) { v -> edit { it.copy(wordSwipe = v) } }
            SwitchRow("Slide on space to move the cursor", checked = style.cursorSlide) { v -> edit { it.copy(cursorSlide = v) } }
            SliderRow("Long-press delay", style.longPressMs, 150..700, " ms") { v -> edit { it.copy(longPressMs = v) } }
        }
        Section("Writing", Icons.Icon.PEN) {
            SwitchRow("Autocorrect", "Fixes likely typos when you type a space; backspace undoes it", style.autoCorrect) { v -> edit { it.copy(autoCorrect = v) } }
            SwitchRow("Auto-capitalise", "A capital letter at the start of a sentence", style.autoCaps) { v -> edit { it.copy(autoCaps = v) } }
            SwitchRow("Double space makes a full stop", "Two spaces after a word type \". \"", style.doubleSpacePeriod) { v -> edit { it.copy(doubleSpacePeriod = v) } }
            val context = LocalContext.current
            var punct by remember { mutableStateOf(app.wisp.keyboard.settings.WispSettings.get(context).getBoolean("voice_auto_punct", true)) }
            SwitchRow("Punctuate dictation", "Voice typing adds capitals and punctuation; off types the words as spoken", punct) { v -> punct = v; app.wisp.keyboard.settings.WispSettings.get(context).putBoolean("voice_auto_punct", v) }
        }
        Section("Text shortcuts", Icons.Icon.BOLT) {
            Text("One per line, as word=expansion. Typing the word and a space types the expansion.", style = MaterialTheme.typography.bodySmall)
            androidx.compose.material3.OutlinedTextField(style.shortcuts, { v -> edit { it.copy(shortcuts = v) } }, Modifier.fillMaxWidth(), placeholder = { Text("omw=On my way") }, minLines = 3)
        }
        RewriteSection()
    }
}

/** Rewrite is the one feature that sends text off the phone, so it is off until switched on here, with the user's own provider and key. */
@Composable
private fun RewriteSection() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(RewriteSettings.isOn(context)) }
    var address by remember { mutableStateOf(RewriteSettings.address(context)) }
    var model by remember { mutableStateOf(RewriteSettings.model(context)) }
    var hasKey by remember { mutableStateOf(RewriteSettings.hasKey(context)) }
    var key by remember { mutableStateOf("") }
    Section("Rewrite", Icons.Icon.SPARKLE) {
        SwitchRow("Rewrite with AI", "Adds a button to the toolbar that polishes, shortens or translates your text using your Groq key (or a custom provider).", on) { v -> on = v; RewriteSettings.setOn(context, v) }
        if (!on) return@Section
        val usingGroq = !RewriteSettings.hasOwnKey(context) && app.wisp.keyboard.voice.GroqSettings.hasKey(context)
        Text(
            if (usingGroq) "Reusing your saved Groq API key automatically on ${RewriteSettings.host(context)}."
            else "The text you choose to rewrite is sent to ${RewriteSettings.host(context)} with your key, only when you open Rewrite. Leave the key blank to reuse your Groq key.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text(if (RewriteSettings.hasOwnKey(context)) "Custom API key (saved; enter to replace)" else if (usingGroq) "Optional custom API key (using Groq key)" else "API key") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ RewriteSettings.setKey(context, key); key = ""; hasKey = RewriteSettings.hasKey(context) }, enabled = key.isNotBlank()) { Text("Save key") }
            if (RewriteSettings.hasOwnKey(context)) TextButton({ RewriteSettings.setKey(context, ""); hasKey = RewriteSettings.hasKey(context) }) { Text("Use Groq key instead") }
        }
        OutlinedTextField(address, { address = it; RewriteSettings.setAddress(context, it) }, Modifier.fillMaxWidth(), label = { Text("Provider address") }, placeholder = { Text(RewriteSettings.DEFAULT_ADDRESS) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
        OutlinedTextField(model, { model = it; RewriteSettings.setModel(context, it) }, Modifier.fillMaxWidth(), label = { Text("Model") }, placeholder = { Text(RewriteSettings.DEFAULT_MODEL) }, singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
        Text("Works with OpenRouter and any provider that speaks the OpenAI chat format (OpenAI, Groq, Mistral and others): put its address ending in /v1 and one of its model names.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
