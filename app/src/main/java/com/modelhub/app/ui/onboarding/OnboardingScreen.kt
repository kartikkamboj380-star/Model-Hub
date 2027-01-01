package com.modelhub.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.modelhub.app.R
import com.modelhub.app.ui.theme.LocalTypography

private data class OnboardingStep(
    val icon: @Composable () -> Unit,
    val title: String,
    val body: String,
)

/**
 * First-run onboarding (brief §6): three calm pages, then straight into the
 * app. No accounts, no ads, nothing to configure up front.
 */
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val typography = LocalTypography.current
    val steps = listOf(
        OnboardingStep(
            icon = { Icon(Icons.Filled.Phone, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = stringResource(R.string.onboarding_title_1),
            body = stringResource(R.string.onboarding_body_1),
        ),
        OnboardingStep(
            icon = { Icon(Icons.Filled.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = stringResource(R.string.onboarding_title_2),
            body = stringResource(R.string.onboarding_body_2),
        ),
        OnboardingStep(
            icon = { Icon(Icons.Filled.Settings, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = stringResource(R.string.onboarding_title_3),
            body = stringResource(R.string.onboarding_body_3),
        ),
    )
    var page by remember { mutableIntStateOf(0) }
    val step = steps[page]

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            steps.forEachIndexed { index, _ ->
                Spacer(
                    Modifier
                        .height(6.dp)
                        .width(if (index == page) 20.dp else 6.dp)
                        .clip(CircleShape)
                        .background(
                            if (index == page) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        ),
                )
            }
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            step.icon()
            Text(step.title, style = typography.headline, fontWeight = FontWeight.Bold)
            Text(step.body, style = typography.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (page < steps.lastIndex) {
                Button(onClick = { page++ }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.onboarding_next)) }
                OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.onboarding_skip)) }
            } else {
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Check, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.onboarding_get_started))
                }
            }
        }
    }
}
