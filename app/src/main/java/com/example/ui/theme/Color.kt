package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Cream Honey palette (light theme, Kuldeep's choice)
val HoneyPrimary = Color(0xFFF2B705)
val HoneyPrimaryDark = Color(0xFFD99E06)
val HoneyContainer = Color(0xFFFFE9A8)
val HoneyOnContainer = Color(0xFF5C4300)
val TealAccent = Color(0xFF0E7C66)
val TealContainer = Color(0xFFD9F0E9)
val CreamBackground = Color(0xFFFFF9EC)
val CreamSurface = Color(0xFFFFFFFF).copy(alpha = 0.78f)
val CreamSurfaceVariant = Color(0xFFFFF3D6).copy(alpha = 0.85f)
val CreamBorder = Color(0xFFF0E4C8)
val WarmText = Color(0xFF2B2118)
val WarmTextVariant = Color(0xFF7A6A55)

// Legacy names kept so existing screens compile unchanged
val PrimaryBlue = HoneyPrimary
val PrimaryBlueDark = HoneyPrimaryDark
val PrimaryBlueContainer = HoneyContainer
val PrimaryBlueContainerDark = HoneyContainer
val SecondaryCyan = TealAccent
val SecondaryCyanDark = TealAccent
val SecondaryContainer = TealContainer
val SecondaryContainerDark = TealContainer
val DarkBackground = CreamBackground
val DarkSurface = CreamSurface
val DarkSurfaceElevated = CreamSurfaceVariant
val DarkSurfaceBorder = CreamBorder
val LightBackground = CreamBackground
val LightSurface = CreamSurface
val LightSurfaceElevated = CreamSurfaceVariant
val LightSurfaceBorder = CreamBorder

// Chat bubbles: sent = soft honey, received = white
val SenderBubbleLight = Color(0xFFFFE9A8)
val SenderBubbleDark = Color(0xFFFFE9A8)
val ReceiverBubbleLight = Color(0xFFFFFFFF)
val ReceiverBubbleDark = Color(0xFFFFFFFF)

// Status
val OnlineGreen = TealAccent
val OfflineGray = Color(0xFFB8A88F)
val SeenCyan = TealAccent
