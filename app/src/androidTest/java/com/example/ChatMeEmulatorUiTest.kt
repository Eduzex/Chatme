package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.example.call.CallPhase
import com.example.call.CallScreen
import com.example.call.CallState
import com.example.call.IncomingCall
import com.example.data.model.Chat
import com.example.data.model.Group
import com.example.data.model.GroupMessage
import com.example.data.model.Message
import com.example.ui.components.CreatePollDialog
import com.example.ui.components.ErrorLogSection
import com.example.ui.components.FullScreenImageViewer
import com.example.ui.components.PollBubble
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ChatCard
import com.example.ui.screens.GroupCard
import com.example.ui.screens.GroupMessageBubble
import com.example.ui.screens.MessageBubble
import com.example.ui.theme.LinkUpMessengerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Emulator UI tests with fake data only. No real Gmail/Firebase account is used:
 * screens that need repositories are covered through their pure sub-composables
 * (cards/bubbles/dialogs), which is where rendering/interaction bugs show up.
 */
class ChatMeEmulatorUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun loginScreen_showsGoogleButton() {
        composeRule.setContent {
            LinkUpMessengerTheme { AuthScreen(onAuthSuccess = {}) }
        }
        composeRule.onNodeWithTag("auth_screen").assertIsDisplayed()
        composeRule.onNodeWithText("Welcome to ChatMe").assertIsDisplayed()
        composeRule.onNodeWithTag("google_signin_button").assertIsDisplayed()
        composeRule.onNodeWithText("Continue with Google").assertIsDisplayed()
        // Do not click: that would launch the real Credential Manager flow.
    }

    @Test
    fun chatList_cardsShowPartnerGroupAndTyping() {
        var openedPartner = ""
        var openedGroup = false
        val chat = Chat(
            chatId = "chat1",
            participants = listOf("me", "friend"),
            participantDetails = mapOf(
                "friend" to mapOf("name" to "Dost", "userId" to "dost", "profileImage" to "")
            ),
            lastMessage = "hello bhai",
            typing = mapOf("friend" to System.currentTimeMillis())
        )
        val group = Group(
            groupId = "g1", id = "g1", groupName = "Family",
            members = listOf("me", "friend"), memberCount = 2
        )
        composeRule.setContent {
            LinkUpMessengerTheme {
                androidx.compose.foundation.layout.Column {
                    ChatCard(
                        chat = chat, currentUserId = "me", isPinned = false,
                        onChatClick = { uid, _, _ -> openedPartner = uid },
                        onLongClick = {}
                    )
                    GroupCard(
                        group = group, currentUserId = "me",
                        onClick = { openedGroup = true }, onLongClick = {}
                    )
                }
            }
        }
        composeRule.onNodeWithTag("chat_card_chat1").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("group_card_g1").assertIsDisplayed().performClick()
        assertEquals("friend", openedPartner)
        assertTrue(openedGroup)
    }

    @Test
    fun conversation_bubbleShowsTextAndViewOnceTap() {
        var viewOnceOpened = false
        composeRule.setContent {
            LinkUpMessengerTheme {
                androidx.compose.foundation.layout.Column {
                    MessageBubble(
                        message = Message(
                            messageId = "m1", senderId = "friend", text = "namaste",
                            messageType = "text"
                        ),
                        isMine = false, currentUserId = "me",
                        onReplyClick = {}, onImageClick = { _, _ -> }
                    )
                    MessageBubble(
                        message = Message(
                            messageId = "m2", senderId = "friend", messageType = "image",
                            imageUrl = "https://example.invalid/x.jpg", viewOnce = true
                        ),
                        isMine = false, currentUserId = "me",
                        onReplyClick = {},
                        onViewOnceOpen = { viewOnceOpened = true },
                        onImageClick = { _, _ -> }
                    )
                }
            }
        }
        composeRule.onNodeWithText("namaste").assertIsDisplayed()
        composeRule.onNodeWithText("👁 1 baar dekho — tap karo").assertIsDisplayed().performClick()
        // Photo URL invalid hai: load fail par view-once consume NAHI hona
        // chahiye (mark viewed sirf successful load par), retry dikhe.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("👁 Photo load nahi hui — dobara tap karo")
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("load fail par onViewOnceOpen nahi fire hona chahiye", !viewOnceOpened)
    }

    @Test
    fun group_bubbleShowsText() {
        composeRule.setContent {
            LinkUpMessengerTheme {
                GroupMessageBubble(
                    message = GroupMessage(
                        messageId = "gm1", groupId = "g1", senderId = "friend",
                        senderName = "Dost", text = "group hello", messageType = "text"
                    ),
                    isMine = false, currentUserId = "me",
                    onReplyClick = {}, onImageClick = { _, _ -> }
                )
            }
        }
        composeRule.onNodeWithText("group hello").assertIsDisplayed()
    }

    @Test
    fun pollDialog_createFiresWithOptions() {
        var createdQuestion = ""
        var createdOptions: List<String> = emptyList()
        composeRule.setContent {
            LinkUpMessengerTheme {
                CreatePollDialog(
                    onDismiss = {},
                    onCreate = { q, options, _ ->
                        createdQuestion = q
                        createdOptions = options
                    }
                )
            }
        }
        composeRule.onNodeWithText("📊 Poll banao").assertIsDisplayed()
        composeRule.onNodeWithText("Question").performTextInput("Khana kya hai?")
        composeRule.onNodeWithText("Option 1").performTextInput("Dal")
        composeRule.onNodeWithText("Option 2").performTextInput("Sabzi")
        composeRule.onNodeWithText("Poll bhejo").performClick()
        assertEquals("Khana kya hai?", createdQuestion)
        assertEquals(listOf("Dal", "Sabzi"), createdOptions)
    }

    @Test
    fun pollBubble_voteTapFires() {
        var voted = -1
        composeRule.setContent {
            LinkUpMessengerTheme {
                PollBubble(
                    message = GroupMessage(
                        messageId = "p1", groupId = "g1", senderId = "friend",
                        messageType = "poll", pollQuestion = "Trip kab?",
                        pollOptions = listOf("Kal", "Parso"), pollVotes = emptyMap()
                    ),
                    currentUid = "me",
                    onVote = { voted = it }
                )
            }
        }
        composeRule.onNodeWithText("📊 Trip kab?").assertIsDisplayed()
        composeRule.onNodeWithText("Parso").performClick()
        assertEquals(1, voted)
    }

    @Test
    fun errorLogSection_shows() {
        composeRule.setContent {
            LinkUpMessengerTheme { ErrorLogSection() }
        }
        composeRule.onNodeWithText("Error log").assertIsDisplayed()
    }

    @Test
    fun viewOnceViewer_hasNoSaveButton() {
        composeRule.setContent {
            LinkUpMessengerTheme {
                FullScreenImageViewer(
                    imageUrl = "https://example.invalid/x.jpg",
                    onDismiss = {},
                    viewOnce = true
                )
            }
        }
        composeRule.onNodeWithTag("fullscreen_image_viewer").assertIsDisplayed()
        composeRule.onNodeWithTag("save_image_button").assertDoesNotExist()
        composeRule.onNodeWithTag("close_image_viewer_button").assertIsDisplayed()
    }

    @Test
    fun incomingCall_acceptAndDeclineFire() {
        var accepted = false
        var declined = false
        val state = CallState(
            phase = CallPhase.INCOMING_RINGING,
            isVideo = false,
            incoming = IncomingCall(
                callId = "c1", callerId = "friend", callerName = "Dost",
                callerImage = "", chatId = "chat1", groupId = "",
                isVideo = false, calleeIds = listOf("me"),
                participants = listOf("friend", "me"),
                createdAtMillis = System.currentTimeMillis()
            )
        )
        composeRule.setContent {
            LinkUpMessengerTheme {
                CallScreen(
                    state = state,
                    onToggleMute = {}, onToggleCamera = {}, onFlipCamera = {},
                    onToggleSpeaker = {}, onEnd = {},
                    onAccept = { accepted = true },
                    onDecline = { declined = true }
                )
            }
        }
        composeRule.onNodeWithText("Dost").assertIsDisplayed()
        composeRule.onNodeWithText("Incoming voice call").assertIsDisplayed()
        composeRule.onNodeWithText("Accept").performClick()
        assertTrue(accepted)
        composeRule.onNodeWithText("Decline").performClick()
        assertTrue(declined)
    }
}
