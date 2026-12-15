package de.mohrin.babyphone.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import de.mohrin.babyphone.R

/** Public privacy policy (required by Google Play for apps that use camera and microphone). */
const val PRIVACY_POLICY_URL = "https://mohrin.de/babyphone/privacy.html"

/** Small text link "Privacy policy" that opens [PRIVACY_POLICY_URL] in the browser. */
@Composable
fun PrivacyLink(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    TextButton(
        modifier = modifier,
        onClick = {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_POLICY_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, PRIVACY_POLICY_URL, Toast.LENGTH_LONG).show()
            }
        },
    ) {
        Text(
            stringResource(R.string.privacy_policy),
            style = MaterialTheme.typography.labelMedium,
            textDecoration = TextDecoration.Underline,
        )
    }
}
