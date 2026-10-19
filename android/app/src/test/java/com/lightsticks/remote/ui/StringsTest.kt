package com.lightsticks.remote.ui

import com.lightsticks.remote.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StringsTest {
    private val res get() = RuntimeEnvironment.getApplication().resources

    private fun sticks(vararg n: Int) = n.map { res.getQuantityString(R.plurals.preset_sticks, it, it) }

    @Test
    fun `english is the default`() {
        assertEquals(listOf("1 stick", "2 sticks", "0 sticks"), sticks(1, 2, 0))
    }

    @Test
    @Config(qualifiers = "ru")
    fun `russian stick count agrees with the number`() {
        assertEquals(
            listOf("0 палок", "1 палка", "2 палки", "4 палки", "5 палок", "11 палок", "21 палка", "112 палок", "103 палки"),
            sticks(0, 1, 2, 4, 5, 11, 21, 112, 103),
        )
    }

    @Test
    @Config(qualifiers = "ru")
    fun `russian conflict banner takes the genitive`() {
        assertEquals(
            listOf("У 2 палок", "У 21 палки", "У 11 палок"),
            listOf(2, 21, 11).map { res.getQuantityString(R.plurals.conflict_banner, it, it).substringBefore(" одинаковые") },
        )
    }
}
