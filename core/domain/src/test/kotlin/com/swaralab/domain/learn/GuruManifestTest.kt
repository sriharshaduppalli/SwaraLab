package com.swaralab.domain.learn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuruManifestTest {
    @Test
    fun plainEmailRejectsMailtoParameterInjection() {
        assertEquals("waitlist@swaralab.app", plainEmailOrNull("  waitlist@swaralab.app "))
        assertNull(plainEmailOrNull("me@evil.example?bcc=all@x.com"))
        assertNull(plainEmailOrNull("a@b.com&body=hi"))
        assertNull(plainEmailOrNull("two words@x.com"))
        assertNull(plainEmailOrNull("not-an-email"))
        assertNull(plainEmailOrNull(null))
    }

    @Test
    fun parsesEnabledTeachersAndDropsUnverifiedOnes() {
        val gurus = GuruManifestParser.parse(
            """
            {"version":1,"gurus":[
              {"id":"guru-1","name":"Meera Iyer","title":"Carnatic vocal coach",
               "specialty":"Carnatic · Varnam to Kriti","languagesTaught":["Carnatic"],
               "languagesSpoken":["Tamil","English"],"experienceYears":12,
               "sessionMinutes":45,"feeText":"₹900 / 45 min","enabled":true,
               "bookingUrl":"https://calendly.com/example/meera","bio":"Performing artist."},
              {"id":"guru-2","name":"Pending Verification","enabled":false,
               "whatsappNumber":"919999999999"},
              {"id":"","name":"No id","enabled":true},
              {"id":"guru-3","name":"","enabled":true}
            ]}
            """.trimIndent(),
        )
        assertEquals(1, gurus.size)
        assertEquals("Meera Iyer", gurus[0].name)
        assertEquals(listOf("Tamil", "English"), gurus[0].languagesSpoken)
        assertEquals("https://calendly.com/example/meera", gurus[0].bookingUrl)
    }

    @Test
    fun malformedManifestsYieldEmptyListInsteadOfCrashing() {
        assertTrue(GuruManifestParser.parse("").isEmpty())
        assertTrue(GuruManifestParser.parse("{\"gurus\":42}").isEmpty())
        assertTrue(GuruManifestParser.parse("garbage").isEmpty())
    }

    @Test
    fun emptyFeedIsValidButBrokenOrUnsupportedFeedIsNot() {
        val manifest = GuruManifestParser.parseManifestOrNull(
            """{"version":1,"gurus":[],"notifyEmail":"lessons@example.org"}""",
        )
        assertEquals(emptyList<GuruProfile>(), manifest?.gurus)
        assertEquals("lessons@example.org", manifest?.notifyEmail)
        assertNull(GuruManifestParser.parseManifestOrNull("garbage"))
        assertNull(GuruManifestParser.parseManifestOrNull("""{"version":2,"gurus":[]}"""))
    }

    @Test
    fun contactButtonsHaveDistinctValidatedDestinations() {
        val guru = GuruProfile(
            id = "test", name = "Test Teacher", bookingUrl = "https://example.org/book",
            whatsappNumber = "+91 98765 43210", contactEmail = "teacher@example.org",
        )
        val links = guru.contactLinks()
        assertEquals("https://example.org/book", links[GuruContactChannel.BOOKING])
        assertEquals("https://wa.me/919876543210", links[GuruContactChannel.WHATSAPP])
        assertEquals("mailto:teacher@example.org", links[GuruContactChannel.EMAIL])
        assertTrue(guru.copy(
            bookingUrl = "javascript:alert(1)", whatsappNumber = "123", contactEmail = "bad",
        ).contactLinks().isEmpty())
    }
}
