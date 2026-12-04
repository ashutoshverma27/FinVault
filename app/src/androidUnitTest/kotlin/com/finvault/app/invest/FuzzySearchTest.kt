package com.finvault.app.invest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzySearchTest {
    private val names = listOf(
        "Motilal Oswal Midcap Fund",
        "Motilal Oswal Large and Midcap Fund - Direct Plan - Growth",
        "Nippon India Small Cap Fund - Direct Plan - Growth Option",
        "Parag Parikh Flexi Cap Fund - Direct Plan - Growth",
        "HDFC Small Cap Fund - Direct Plan - Growth Option",
        "ICICI Prudential Large Cap Fund (erstwhile Bluechip Fund) - Direct Plan - Growth"
    )

    private fun best(q: String) = names.maxByOrNull { FuzzySearch.score(q, it) }!!.takeIf { FuzzySearch.score(q, it) > 0 }

    @Test fun typo() = assertEquals("Motilal Oswal Midcap Fund", best("motiwal midcap"))
    @Test fun typoInOtherWord() = assertTrue(best("nipon smal cap")!!.startsWith("Nippon India Small Cap"))
    @Test fun joinedWords() = assertTrue(best("hdfc smallcap")!!.startsWith("HDFC Small Cap"))
    @Test fun splitWords() = assertEquals("Motilal Oswal Midcap Fund", best("motilal mid cap"))
    @Test fun alias() = assertTrue(best("ppfas flexi")!!.startsWith("Parag Parikh"))
    @Test fun oldName() = assertTrue(best("icici bluechip")!!.startsWith("ICICI Prudential Large Cap"))
    @Test fun noMatch() = assertEquals(0.0, FuzzySearch.score("quant tech", names[0]), 0.0)
}
