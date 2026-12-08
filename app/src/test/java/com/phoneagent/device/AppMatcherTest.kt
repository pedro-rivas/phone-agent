package com.phoneagent.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppMatcherTest {
    private val apps = listOf(
        AppInfo("Clock", "com.google.android.deskclock"),
        AppInfo("Settings", "com.android.settings"),
        AppInfo("Messages", "com.google.android.apps.messaging"),
        AppInfo("WhatsApp", "com.whatsapp"),
        AppInfo("WhatsApp Business", "com.whatsapp.w4b"),
    )

    @Test fun exactLabelIgnoringCase() = assertEquals("com.android.settings", AppMatcher.find("settings", apps)?.packageName)
    @Test fun packageName() = assertEquals("com.whatsapp.w4b", AppMatcher.find("com.whatsapp.w4b", apps)?.packageName)
    @Test fun prefixPrefersShortest() = assertEquals("com.whatsapp", AppMatcher.find("whats", apps)?.packageName)
    @Test fun labelInsideQuery() = assertEquals("com.google.android.deskclock", AppMatcher.find("the Clock app", apps)?.packageName)
    @Test fun packageNameFallback() = assertEquals("com.campfiremobile",
        AppMatcher.find("campfire", apps + AppInfo("CF Creators", "com.campfiremobile"))?.packageName)
    @Test fun noMatch()= assertNull(AppMatcher.find("Telegram", apps))
    @Test fun blank() = assertNull(AppMatcher.find("  ", apps))
}
