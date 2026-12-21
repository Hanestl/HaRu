package com.hanestl.flule34

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// One accessibility announcement and no clocks, image requests or paging sentinels.
@Composable
internal fun LoadingVideoGrid(columns: Int, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.loading_video_grid)
    val surface = MaterialTheme.colorScheme.surfaceVariant
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f)
    val gap = Arrangement.spacedBy(6.dp)
    val count = columns.coerceAtLeast(1)
    Column(modifier.padding(horizontal = 6.dp, vertical = 4.dp).semantics {
        contentDescription = description
        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
    }, verticalArrangement = gap) {
        repeat(if (count == 1) 3 else 5) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
                repeat(count) {
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp))) {
                        Spacer(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(surface))
                        Column(Modifier.padding(10.dp), verticalArrangement = gap) {
                            Spacer(Modifier.fillMaxWidth(.90f).height(13.dp).background(line, RoundedCornerShape(4.dp)))
                            Spacer(Modifier.fillMaxWidth(.56f).height(10.dp).background(line, RoundedCornerShape(4.dp)))
                        }
                    }
                }
            }
        }
    }
}
