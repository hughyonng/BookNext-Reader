package com.booknext.app.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
internal fun BilingualBarButton(tint: Color, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .widthIn(min = 64.dp)
            .heightIn(min = 52.dp)
            .padding(4.dp),
    ) {
        Icon(Icons.Default.Translate, contentDescription = "双语", tint = tint, modifier = Modifier.size(24.dp))
        Text("双语", style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

internal fun colorFor(key: String): Color = when (key) {
    "warm" -> Color(0xFF8A8179)
    "blue" -> Color(0xFF7890A2)
    "sage" -> Color(0xFF7C8C78)
    "clay" -> Color(0xFFA07B6F)
    "plum" -> Color(0xFF8A7887)
    else -> Color.Unspecified
}
