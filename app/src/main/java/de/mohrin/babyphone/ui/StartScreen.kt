package de.mohrin.babyphone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import android.text.format.DateFormat
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.mohrin.babyphone.R
import de.mohrin.babyphone.UnitRole
import java.util.Date

@Composable
fun StartScreen(lastRole: UnitRole?, babyStoppedAtMs: Long?, onBaby: () -> Unit, onParent: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .safeDrawingPadding()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.start_subtitle), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
            if (babyStoppedAtMs != null) BabyStoppedCard(babyStoppedAtMs)
            RoleButton(
                title = stringResource(R.string.role_baby),
                description = stringResource(R.string.role_baby_desc),
                highlighted = lastRole == UnitRole.BABY,
                onClick = onBaby,
            )
            RoleButton(
                title = stringResource(R.string.role_parent),
                description = stringResource(R.string.role_parent_desc),
                highlighted = lastRole == UnitRole.PARENT,
                onClick = onParent,
            )
            PrivacyLink()
        }
    }
}

@Composable
private fun RoleButton(title: String, description: String, highlighted: Boolean, onClick: () -> Unit) {
    val content: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(description, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            if (highlighted) Text(stringResource(R.string.last_used), style = MaterialTheme.typography.labelMedium)
        }
    }
    val modifier = Modifier
        .fillMaxWidth()
        .height(140.dp)
    if (highlighted) {
        Button(onClick = onClick, modifier = modifier, colors = ButtonDefaults.buttonColors()) { content() }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) { content() }
    }
}

/** "The baby unit was stopped at 21:14": monitoring ended on purpose (no alarm). */
@Composable
fun BabyStoppedCard(atWallMs: Long) {
    val context = LocalContext.current
    val time = DateFormat.getTimeFormat(context).format(Date(atWallMs))
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.baby_stopped_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.baby_stopped_card, time), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
