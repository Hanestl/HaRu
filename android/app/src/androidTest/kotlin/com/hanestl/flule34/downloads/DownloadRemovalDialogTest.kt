package com.hanestl.flule34.downloads

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DownloadRemovalDialogTest {
    @get:Rule val ui = createComposeRule()

    private val legacy = Download("1", "legacy", Video(Site.R34, "1", "Sample", ""),
        "720p", "sample.mp4", "complete", 128, 0, "/Download/sample.mp4", "")

    @Test fun playableLegacyFileWithoutTotalOnlyOffersRecordRemoval() = checkProtected(legacy)

    @Test fun playableLegacyFileWithoutNameOnlyOffersRecordRemoval() =
        checkProtected(legacy.copy(name = "", total = 128))

    private fun checkProtected(row: Download) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val status = row.classifyFile("sample.mp4", 128)
        assertEquals(DownloadFileStatus.VALID, status)
        var confirmed: DeleteMode? = null
        ui.setContent {
            MaterialTheme {
                DeleteDialog(DownloadRemoval(listOf(row), bulk = false, file = status), {}) { confirmed = it }
            }
        }
        ui.onNodeWithText(context.getString(R.string.downloads_unverified_hint)).assertIsDisplayed()
        ui.onNodeWithText(context.getString(R.string.downloads_one_file)).assertDoesNotExist()
        ui.onNodeWithText(context.getString(R.string.downloads_only_record)).performClick()
        ui.runOnIdle { assertEquals(DeleteMode.RECORDS, confirmed) }
    }
}
