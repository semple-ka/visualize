package com.example.ui.screens

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.example.R

@Composable
fun FirstTimeGuideDialog(
    onDismiss: () -> Unit
) {
    var step by remember { mutableIntStateOf(0) }
    val titles = listOf(
        stringResource(R.string.guide_step1_title),
        stringResource(R.string.guide_step2_title),
        stringResource(R.string.guide_step3_title)
    )
    val bodies = listOf(
        stringResource(R.string.guide_step1_desc),
        stringResource(R.string.guide_step2_desc),
        stringResource(R.string.guide_step3_desc)
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(titles[step]) },
        text = { Text(bodies[step]) },
        confirmButton = {
            Button(
                onClick = {
                    if (step < 2) step++ else onDismiss()
                },
                modifier = Modifier.testTag("guide_next_button")
            ) {
                Text(if (step < 2) stringResource(R.string.guide_next) else stringResource(R.string.guide_done))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("guide_skip_button")
            ) {
                Text(stringResource(R.string.guide_skip))
            }
        }
    )
}
