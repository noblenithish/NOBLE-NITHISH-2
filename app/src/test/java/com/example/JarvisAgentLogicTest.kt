package com.example

import com.example.core.accessibility.JarvisAccessibilityBridge
import com.example.core.ai.LocalDeviceCommandRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisAgentLogicTest {

    @Test
    fun sensitiveLabelsAlwaysTriggerConfirmationGate() {
        assertTrue(JarvisAccessibilityBridge.isSensitiveLabel("Pay Now"))
        assertTrue(JarvisAccessibilityBridge.isSensitiveLabel("Place Order"))
        assertTrue(JarvisAccessibilityBridge.isSensitiveLabel("Proceed to Checkout"))
        assertTrue(JarvisAccessibilityBridge.isSensitiveLabel("Send"))
        assertTrue(JarvisAccessibilityBridge.isSensitiveLabel("Send email"))
        assertTrue(JarvisAccessibilityBridge.isSensitiveLabel("Delete account"))
        assertTrue(JarvisAccessibilityBridge.isSensitiveLabel("Confirm Booking"))

        assertFalse(JarvisAccessibilityBridge.isSensitiveLabel("Search restaurants"))
        assertFalse(JarvisAccessibilityBridge.isSensitiveLabel("Menu"))
        assertFalse(JarvisAccessibilityBridge.isSensitiveLabel("Sender details"))
        assertFalse(JarvisAccessibilityBridge.isSensitiveLabel("Next"))
    }

    @Test
    fun hybridFastRouterHandlesInstantCommands() {
        val scroll = LocalDeviceCommandRouter.tryFastRoute("Hey Jarvis, scroll down")
        assertNotNull(scroll)
        assertEquals("scroll_screen", scroll?.steps?.first()?.actionId)
        assertEquals("down", scroll?.steps?.first()?.target)

        val back = LocalDeviceCommandRouter.tryFastRoute("go back")
        assertEquals("global_action", back?.steps?.first()?.actionId)
        assertEquals("back", back?.steps?.first()?.target)

        val food = LocalDeviceCommandRouter.tryFastRoute("order food biryani")
        assertEquals("order_food", food?.steps?.first()?.actionId)
        assertTrue(food?.steps?.first()?.requiresConfirmation == true)

        val movie = LocalDeviceCommandRouter.tryFastRoute("book movie tickets for Dune")
        assertEquals("search_movies", movie?.steps?.first()?.actionId)
        assertTrue(movie?.steps?.first()?.requiresConfirmation == true)

        // Conversational prompts should fall through to Gemini
        assertNull(LocalDeviceCommandRouter.tryFastRoute("Explain how photosynthesis works in simple terms"))
    }
}
