package com.dualboost.downloader

import com.dualboost.downloader.data.DownloadState
import com.dualboost.downloader.social.MediaQuality
import com.dualboost.downloader.social.SocialIntakeState
import com.dualboost.downloader.social.SocialMediaAsset
import com.dualboost.downloader.social.SocialMediaResolver
import com.dualboost.downloader.social.SocialPlatform
import com.dualboost.downloader.ui.MainViewModel
import com.dualboost.downloader.ui.PrimaryActionUiState
import com.dualboost.downloader.ui.cleanDisplayName
import com.dualboost.downloader.ui.extractHttpUrl
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Seam7ViewModelAndUiHelpersTddTest {

    @Test
    fun testPrimaryActionUiState_RejectsCleartextHttpAndMalformedHttpsUrls() {
        assertFalse(
            "Cleartext http:// must be disabled because app blocks cleartext traffic",
            PrimaryActionUiState.resolve(DownloadState.Idle, "http://example.com/file.zip").isEnabled
        )
        assertFalse(
            "Bare https:// must be disabled",
            PrimaryActionUiState.resolve(DownloadState.Idle, "https://").isEnabled
        )
        assertFalse(
            "Malformed https:// URL with space must be disabled",
            PrimaryActionUiState.resolve(DownloadState.Idle, "https://bad host/file.zip").isEnabled
        )
        assertTrue(
            "Valid https:// URL must be enabled",
            PrimaryActionUiState.resolve(DownloadState.Idle, "https://example.com/file.zip").isEnabled
        )
    }

    @Test
    fun testCleanDisplayName_PreservesPlusAndDoesNotCorrupt_20Substrings() {
        assertEquals("C++_Guide.pdf", cleanDisplayName("C++_Guide.pdf"))
        assertEquals("Movie+1080p.mkv", cleanDisplayName("Movie+1080p.mkv"))
        assertEquals("file_2025.zip", cleanDisplayName("file_2025.zip"))
        assertEquals("backup_200MB.zip", cleanDisplayName("backup_200MB.zip"))
        assertEquals("My Movie 2026.mkv", cleanDisplayName("My%20Movie%202026.mkv"))
    }

    @Test
    fun testMainViewModel_TypingSocialUrlDoesNotInterruptWithModalSheet() {
        val vm = MainViewModel(repository = null)
        vm.onUrlChanged("https://youtube.com")
        assertEquals(
            "Typing a URL must not pop SocialMediaModalSheet mid-keystroke",
            SocialIntakeState.Idle,
            vm.socialIntakeState.value
        )
        vm.onUrlChanged("https://youtube.com/watch?v=dQw4w9WgXcQ")
        assertEquals(SocialIntakeState.Idle, vm.socialIntakeState.value)

        // Explicit check/paste/share still opens the modal
        assertTrue(vm.checkAndPrepareSocialLink("https://youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(vm.socialIntakeState.value is SocialIntakeState.Ready)
    }

    @Test
    fun testMainViewModel_RetryPreservesEnqueueIntentAndDoesNotStartImmediateDownload() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        var attempt = 0
        val resolver = object : SocialMediaResolver() {
            override suspend fun resolve(url: String, quality: MediaQuality): Result<SocialMediaAsset> {
                attempt++
                return if (attempt == 1) {
                    Result.failure(IllegalStateException("timeout"))
                } else {
                    Result.success(
                        SocialMediaAsset(
                            originalUrl = url,
                            platform = SocialPlatform.YOUTUBE,
                            title = "Clip",
                            streamUrl = "https://cdn.example.com/clip.mp4",
                            suggestedFilename = "clip.mp4"
                        )
                    )
                }
            }
        }
        val vm = MainViewModel(repository = null, socialResolverOverride = resolver, coroutineScopeOverride = scope)
        val ytUrl = "https://youtube.com/watch?v=abc12345678"
        vm.enqueueSocialDownload(ytUrl, MediaQuality.HD_720)
        scope.advanceUntilIdle()

        val err = vm.socialIntakeState.value as SocialIntakeState.Error
        vm.retrySocialResolution(ytUrl, err.attemptedQuality)
        scope.advanceUntilIdle()

        assertEquals(
            "Retrying a failed enqueue must NOT overwrite urlInput as an immediate download",
            "",
            vm.urlInput.value
        )
        assertEquals(SocialIntakeState.Idle, vm.socialIntakeState.value)
    }

    @Test
    fun testExtractHttpUrl_StripsWrappingQuotesParensAndTrailingPunctuation() {
        assertEquals("https://example.com/a.zip", extractHttpUrl("Check \"https://example.com/a.zip\""))
        assertEquals("https://example.com/a.zip", extractHttpUrl("(https://example.com/a.zip)"))
        assertEquals("https://example.com/a.zip", extractHttpUrl("Download https://example.com/a.zip."))
        assertEquals("", extractHttpUrl("javascript:alert(1)"))
    }
}
