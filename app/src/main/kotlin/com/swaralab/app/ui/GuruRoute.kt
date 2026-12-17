package com.swaralab.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.swaralab.domain.learn.GuruContactChannel
import com.swaralab.domain.learn.GuruProfile
import com.swaralab.domain.learn.contactLinks
import com.swaralab.ui.BoothCanvas
import com.swaralab.ui.PageHero
import com.swaralab.ui.SwaraColors

/**
 * Book a class: 1-on-1 singing lessons with independent, verified teachers.
 * SwaraLab is a connector only — no payments run through the app; the singer
 * books and pays the teacher directly through the teacher's own channel.
 */
@Composable
fun GuruRoute(
    onBack: () -> Unit,
    title: String = "Book a Class",
    heroBody: String = "Go further with a real teacher. 1-on-1 online classes with experienced singers — booked and paid directly with the teacher. SwaraLab takes no commission.",
    showBack: Boolean = true,
    onOpenVoiceGym: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var gurus by remember { mutableStateOf(GuruFeed.cached(context)) }
    var notifyEmail by remember { mutableStateOf(GuruFeed.notifyEmail(context)) }
    var note by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var profileGuru by remember { mutableStateOf<GuruProfile?>(null) }

    LaunchedEffect(Unit) {
        refreshing = true
        GuruFeed.refresh(context)
        gurus = GuruFeed.cached(context)
        notifyEmail = GuruFeed.notifyEmail(context)
        refreshing = false
    }

    fun joinWaitlist() {
        val email = notifyEmail ?: return
        runCatching {
            context.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(
                        "mailto:$email?subject=" +
                            Uri.encode("SwaraLab mentors — please notify me") +
                            "&body=" +
                            Uri.encode("Hi SwaraLab team, please let me know when singing teachers are available for 1-on-1 classes."),
                    ),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { note = "Could not open an email app on this phone." }
    }

    fun book(guru: GuruProfile, channel: GuruContactChannel? = null) {
        val links = guru.contactLinks()
        val targets = if (channel == null) links.values.toList() else listOfNotNull(links[channel])
        note = null
        for (target in targets) {
            val opened = runCatching {
                val action = if (target.startsWith("mailto:")) Intent.ACTION_SENDTO else Intent.ACTION_VIEW
                context.startActivity(
                    Intent(action, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.isSuccess
            if (opened) return
        }
        note = "Could not open this contact option. Try another contact method on ${guru.name}'s profile."
    }

    BoothCanvas(intensity = 0.5f, modifier = modifier) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PageHero(
                title = title,
                body = heroBody,
                accent = SwaraColors.Teal,
            )
            if (onOpenVoiceGym != null) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = SwaraColors.Card.copy(alpha = 0.9f),
                    border = BorderStroke(1.dp, SwaraColors.Gold.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Train free first",
                            style = MaterialTheme.typography.titleMedium,
                            color = SwaraColors.Ink,
                        )
                        Text(
                            "Warm up in the Voice Gym — match the drone, climb the sargam ladder, and lock into the beat. You will get far more out of every class.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SwaraColors.Muted,
                        )
                        OutlinedButton(onClick = onOpenVoiceGym, modifier = Modifier.fillMaxWidth()) {
                            Text("Open the Voice Gym", maxLines = 1)
                        }
                    }
                }
            }
            if (refreshing) {
                Text(
                    text = "Checking the teacher list…",
                    style = MaterialTheme.typography.bodySmall,
                    color = SwaraColors.Muted,
                )
            }
            note?.let { message ->
                Text(text = message, style = MaterialTheme.typography.bodyMedium, color = SwaraColors.Clay)
            }
            if (gurus.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = SwaraColors.Card.copy(alpha = 0.9f),
                    border = BorderStroke(1.dp, SwaraColors.Line),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Teachers are being verified",
                            style = MaterialTheme.typography.titleMedium,
                            color = SwaraColors.Ink,
                        )
                        Text(
                            "We only list teachers after identity and class format are checked — no fake profiles. Join the waitlist and we will email you when bookings open. Meanwhile, practise free in the Voice Gym.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SwaraColors.Muted,
                        )
                        if (notifyEmail != null) {
                            Button(onClick = ::joinWaitlist, modifier = Modifier.fillMaxWidth()) {
                                Text("Join the mentor waitlist", maxLines = 1)
                            }
                            Text(
                                "Opens your email app to $notifyEmail",
                                style = MaterialTheme.typography.labelSmall,
                                color = SwaraColors.Muted,
                            )
                        }
                        if (onOpenVoiceGym != null) {
                            OutlinedButton(onClick = onOpenVoiceGym, modifier = Modifier.fillMaxWidth()) {
                                Text("Practise in Voice Gym", maxLines = 1)
                            }
                        }
                    }
                }
            }
            gurus.forEach { guru ->
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = SwaraColors.Card.copy(alpha = 0.9f),
                    border = BorderStroke(1.dp, SwaraColors.Teal.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = guru.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = SwaraColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (guru.specialty.isNotBlank()) {
                            Text(
                                text = guru.specialty,
                                style = MaterialTheme.typography.bodyMedium,
                                color = SwaraColors.Teal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = buildList {
                                add("${guru.sessionMinutes} min class")
                                if (guru.experienceYears > 0) add("${guru.experienceYears} yrs experience")
                                if (guru.feeText.isNotBlank()) add(guru.feeText)
                            }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = SwaraColors.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val taught = guru.languagesTaught.take(3).joinToString(" · ")
                        val spoken = guru.languagesSpoken.take(4).joinToString(", ")
                        if (taught.isNotBlank()) {
                            Text(
                                text = "Teaches: $taught",
                                style = MaterialTheme.typography.bodySmall,
                                color = SwaraColors.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (spoken.isNotBlank()) {
                            Text(
                                text = "Speaks: $spoken",
                                style = MaterialTheme.typography.bodySmall,
                                color = SwaraColors.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (guru.bio.isNotBlank()) {
                            Text(
                                text = guru.bio,
                                style = MaterialTheme.typography.bodySmall,
                                color = SwaraColors.Muted,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { book(guru) },
                                enabled = guru.contactLinks().isNotEmpty(),
                                modifier = Modifier.weight(1f),
                            ) { Text("Book a class", maxLines = 1) }
                            OutlinedButton(
                                onClick = { profileGuru = guru },
                                modifier = Modifier.weight(1f),
                            ) { Text("View profile", maxLines = 1) }
                        }
                        Text(
                            text = "Payment goes directly to the teacher · SwaraLab takes no commission",
                            style = MaterialTheme.typography.labelSmall,
                            color = SwaraColors.Muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (showBack) {
                OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Back") }
            }
        }
        profileGuru?.let { guru ->
            TeacherProfileSheet(
                guru = guru,
                onBook = {
                    profileGuru = null
                    book(guru)
                },
                onContact = { channel ->
                    profileGuru = null
                    book(guru, channel)
                },
                onDismiss = { profileGuru = null },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TeacherProfileSheet(
    guru: GuruProfile,
    onBook: () -> Unit,
    onContact: (GuruContactChannel) -> Unit,
    onDismiss: () -> Unit,
) {
    val links = guru.contactLinks()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SwaraColors.Card.copy(alpha = 0.98f),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = guru.name,
                style = MaterialTheme.typography.headlineSmall,
                color = SwaraColors.Ink,
            )
            Text(
                text = guru.title,
                style = MaterialTheme.typography.titleSmall,
                color = SwaraColors.Teal,
            )
            if (guru.specialty.isNotBlank()) {
                Text(
                    text = guru.specialty,
                    style = MaterialTheme.typography.bodyLarge,
                    color = SwaraColors.Ink,
                )
            }
            Text(
                text = buildList {
                    add("${guru.sessionMinutes} min 1-on-1 class")
                    if (guru.experienceYears > 0) add("${guru.experienceYears} years teaching experience")
                    if (guru.feeText.isNotBlank()) add("Fee: ${guru.feeText}")
                }.joinToString("\n"),
                style = MaterialTheme.typography.bodyMedium,
                color = SwaraColors.Gold,
            )
            if (guru.languagesTaught.isNotEmpty()) {
                Text(
                    text = "Teaches: " + guru.languagesTaught.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SwaraColors.Ink,
                )
            }
            if (guru.languagesSpoken.isNotEmpty()) {
                Text(
                    text = "Speaks: " + guru.languagesSpoken.joinToString(", "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SwaraColors.Muted,
                )
            }
            if (guru.bio.isNotBlank()) {
                Text(
                    text = guru.bio,
                    style = MaterialTheme.typography.bodyMedium,
                    color = SwaraColors.Muted,
                )
            }
            Text(
                text = "Independent teacher · confirm availability and fees directly · SwaraLab takes no commission",
                style = MaterialTheme.typography.labelSmall,
                color = SwaraColors.Muted,
            )
            if (GuruContactChannel.BOOKING in links) {
                Button(onClick = { onContact(GuruContactChannel.BOOKING) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Book a class online", maxLines = 1)
                }
            } else if (links.isNotEmpty()) {
                Button(onClick = onBook, modifier = Modifier.fillMaxWidth()) {
                    Text("Book a class", maxLines = 1)
                }
            }
            guru.whatsappNumber?.takeIf { GuruContactChannel.WHATSAPP in links }?.let { number ->
                OutlinedButton(
                    onClick = { onContact(GuruContactChannel.WHATSAPP) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("WhatsApp $number", maxLines = 1) }
            }
            guru.contactEmail?.takeIf { GuruContactChannel.EMAIL in links }?.let { email ->
                OutlinedButton(
                    onClick = { onContact(GuruContactChannel.EMAIL) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Email $email", maxLines = 1) }
            }
        }
    }
}
