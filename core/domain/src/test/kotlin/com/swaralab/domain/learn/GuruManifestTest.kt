package com.swaralab.domain.learn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuruManifestTest {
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
}
