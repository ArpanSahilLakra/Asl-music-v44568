package com.mochyy.mochymusic.ui.screens.vibe

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.vibe.GenreFlexibility
import com.mochyy.mochymusic.vibe.TempoPreference
import com.mochyy.mochymusic.vibe.VibeProfile
import com.mochyy.mochymusic.vibe.VibeVisualMapper
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditVibeProfileDialog(
    profile: VibeProfile,
    accentColor: Color,
    onDismiss: () -> Unit,
    onSave: (VibeProfile) -> Unit,
) {
    var vibeName by remember(profile) { mutableStateOf(profile.vibeName) }
    var primaryMood by remember(profile) { mutableStateOf(profile.primaryMood) }
    var secondaryMood by remember(profile) { mutableStateOf(profile.secondaryMood) }
    var energy by remember(profile) { mutableFloatStateOf(profile.energyScore.toFloat()) }
    var intensity by remember(profile) { mutableFloatStateOf(profile.emotionalIntensity.toFloat()) }
    var tempo by remember(profile) { mutableStateOf(profile.tempoPreference) }
    var genreFlex by remember(profile) { mutableStateOf(profile.genreFlexibility) }
    var language by remember(profile) { mutableStateOf(profile.languagePreference) }
    var tagsText by remember(profile) { mutableStateOf(profile.atmosphereTags.joinToString(", ")) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accentColor,
        unfocusedBorderColor = Color.White.copy(alpha = 0.22f),
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedLabelColor = accentColor,
        unfocusedLabelColor = Color.White.copy(alpha = 0.65f),
        cursorColor = accentColor,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF101320),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Text(
                text = stringResource(R.string.vibe_edit_dialog_title),
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = vibeName,
                    onValueChange = { vibeName = it },
                    label = { Text("Vibe name") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_vibe_name_input"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = primaryMood,
                        onValueChange = { primaryMood = it },
                        label = { Text("Primary mood") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("edit_primary_mood_input"),
                    )
                    OutlinedTextField(
                        value = secondaryMood,
                        onValueChange = { secondaryMood = it },
                        label = { Text("Secondary") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.weight(1f),
                    )
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Energy", fontSize = 13.sp, color = Color.White.copy(alpha = 0.8f))
                        Text(
                            "${energy.roundToInt()}/100",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accentColor,
                        )
                    }
                    Slider(
                        value = energy,
                        onValueChange = { energy = it },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = accentColor,
                            activeTrackColor = accentColor,
                        ),
                        modifier = Modifier.testTag("edit_energy_slider"),
                    )
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Emotional intensity", fontSize = 13.sp, color = Color.White.copy(alpha = 0.8f))
                        Text(
                            "${intensity.roundToInt()}/100",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accentColor,
                        )
                    }
                    Slider(
                        value = intensity,
                        onValueChange = { intensity = it },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = accentColor,
                            activeTrackColor = accentColor,
                        ),
                        modifier = Modifier.testTag("edit_intensity_slider"),
                    )
                }

                Text("Tempo preference", fontSize = 13.sp, color = Color.White.copy(alpha = 0.8f))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TempoPreference.entries.forEach { option ->
                        FilterChip(
                            selected = tempo == option,
                            onClick = { tempo = option },
                            label = { Text(option.label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accentColor.copy(alpha = 0.28f),
                                selectedLabelColor = Color.White,
                                labelColor = Color.White.copy(alpha = 0.72f),
                            ),
                        )
                    }
                }

                Text("Genre flexibility", fontSize = 13.sp, color = Color.White.copy(alpha = 0.8f))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    GenreFlexibility.entries.forEach { option ->
                        FilterChip(
                            selected = genreFlex == option,
                            onClick = { genreFlex = option },
                            label = { Text(option.label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accentColor.copy(alpha = 0.28f),
                                selectedLabelColor = Color.White,
                                labelColor = Color.White.copy(alpha = 0.72f),
                            ),
                        )
                    }
                }

                OutlinedTextField(
                    value = language,
                    onValueChange = { language = it },
                    label = { Text("Language preference (e.g. Any, English, Hindi)") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it },
                    label = { Text("Atmosphere tags (comma separated)") },
                    colors = fieldColors,
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val parsedTags = tagsText.split(",")
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                    onSave(
                        profile.copy(
                            vibeName = vibeName,
                            primaryMood = primaryMood,
                            secondaryMood = secondaryMood,
                            energyScore = energy.roundToInt(),
                            emotionalIntensity = intensity.roundToInt(),
                            tempoPreference = tempo,
                            genreFlexibility = genreFlex,
                            languagePreference = language.ifBlank { "Any" },
                            atmosphereTags = parsedTags.ifEmpty { profile.atmosphereTags },
                            searchQueries = emptyList(),
                        ).validated(),
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                modifier = Modifier.testTag("edit_vibe_save_button"),
            ) {
                Text("Update & Discover", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.White.copy(alpha = 0.7f))
            }
        },
    )
}

@Composable
fun SavedVibesDialog(
    savedVibes: List<VibeProfile>,
    onDismiss: () -> Unit,
    onSelect: (VibeProfile) -> Unit,
    onDelete: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF101320),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Text(
                text = "Saved Vibes (${savedVibes.size})",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
            )
        },
        text = {
            if (savedVibes.isEmpty()) {
                Text(
                    text = "You haven't saved any vibes yet. Tap Save Vibe on any song or atmosphere to keep it here.",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 14.sp,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(savedVibes, key = { it.id }) { vibe ->
                        val visual = remember(vibe) { VibeVisualMapper.mapToVisualTheme(vibe) }
                        val swatchColor = Color(visual.primaryColorArgb)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White.copy(alpha = 0.06f))
                                .border(1.dp, swatchColor.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                .clickable {
                                    onSelect(vibe)
                                    onDismiss()
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(swatchColor),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = vibe.vibeName,
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${vibe.primaryMood} • ${vibe.secondaryMood} • Energy ${vibe.energyScore}",
                                    color = Color.White.copy(alpha = 0.65f),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = { onDelete(vibe.id) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.close),
                                    contentDescription = "Delete saved vibe",
                                    tint = Color.White.copy(alpha = 0.6f),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = Color.White)
            }
        },
    )
}
