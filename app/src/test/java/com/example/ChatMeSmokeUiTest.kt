package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.example.data.model.GroupMessage
import com.example.ui.components.CreatePollDialog
import com.example.ui.components.ErrorLogSection
import com.example.ui.components.PollBubble
import com.example.ui.components.isTypingFresh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Smoke tests for flows that broke in real use on v1.6. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatMeSmokeUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun typingFreshWindow() {
        val now = 1_000_000L
        assertTrue(isTypingFresh(now - 3_000, now))
        assertTrue(isTypingFresh(now - 9_000, now))
        assertFalse(isTypingFresh(now - 11_000, now))
        assertFalse(isTypingFresh(0L, now))
    }

    @Test fun pollBubbleTapVotesOnceAndShowsPending() {
        var votes = mutableListOf<Int>()
        val msg = GroupMessage(
            messageId = "m1", messageType = "poll",
            pollQuestion = "Kal school?", pollOptions = listOf("Haan", "Nahi")
        )
        compose.setContent {
            PollBubble(message = msg, currentUid = "me", pendingVote = 0) { votes += it }
        }
        compose.onNodeWithText("✓ Haan").assertIsDisplayed()
        compose.onNodeWithText("Nahi").performClick()
        assertEquals(listOf(1), votes)
    }

    @Test fun createPollDialogCreates() {
        var created: Pair<String, List<String>>? = null
        compose.setContent {
            CreatePollDialog(onDismiss = {}) { q, o -> created = q to o }
        }
        compose.onNodeWithText("Question").performTextInput("Lunch?")
        compose.onNodeWithText("Option 1").performTextInput("Pizza")
        compose.onNodeWithText("Option 2").performTextInput("Burger")
        compose.onNodeWithText("Poll bhejo").performClick()
        assertEquals("Lunch?" to listOf("Pizza", "Burger"), created)
    }

    @Test fun errorLogSectionOpens() {
        compose.setContent { ErrorLogSection() }
        compose.onNodeWithText("Error log", substring = true).assertIsDisplayed()
    }
}
