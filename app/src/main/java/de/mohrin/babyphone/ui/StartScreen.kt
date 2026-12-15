package de.mohrin.babyphone.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.background
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import android.text.format.DateFormat
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_moon), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(26.dp))
                }
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
            }
            Text(
                stringResource(R.string.start_subtitle),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (babyStoppedAtMs != null) BabyStoppedCard(babyStoppedAtMs)
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
            ) {
                // The last used role comes first (UX.md 3.1, "offen für später" was only the order).
                val roles = listOf(UnitRole.PARENT, UnitRole.BABY).let { if (lastRole == UnitRole.BABY) it.reversed() else it }
                roles.forEach { role ->
                    if (role == UnitRole.PARENT) {
                        RoleCard(
                            title = stringResource(R.string.role_parent),
                            description = stringResource(R.string.role_parent_desc),
                            icon = R.drawable.ic_role_parent,
                            highlighted = lastRole == UnitRole.PARENT,
                            onClick = onParent,
                        )
                    } else {
                        RoleCard(
                            title = stringResource(R.string.role_baby),
                            description = stringResource(R.string.role_baby_desc),
                            icon = R.drawable.ic_role_baby,
                            highlighted = lastRole == UnitRole.BABY,
                            onClick = onBaby,
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { PrivacyLink() }
        }
    }
}

/** A big role card: the last used one is filled (primary), the other has an outline. */
@Composable
private fun RoleCard(title: String, description: String, icon: Int, highlighted: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val container = if (highlighted) scheme.primary else scheme.surfaceVariant
    val content = if (highlighted) scheme.onPrimary else scheme.onSurface
    val sub = if (highlighted) scheme.onPrimary else scheme.onSurfaceVariant
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 112.dp),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        border = if (highlighted) null else BorderStroke(2.dp, scheme.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(if (highlighted) scheme.onPrimary else scheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(icon),
                    contentDescription = null,
                    tint = if (highlighted) scheme.primary else scheme.onPrimaryContainer,
                    modifier = Modifier.size(30.dp),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold)
                Text(description, style = MaterialTheme.typography.bodyMedium, color = sub)
                if (highlighted) {
                    Text(
                        stringResource(R.string.last_used).uppercase(),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.4.sp,
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .background(scheme.onPrimary, RoundedCornerShape(50))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                        color = scheme.primary,
                    )
                }
            }
        }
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
