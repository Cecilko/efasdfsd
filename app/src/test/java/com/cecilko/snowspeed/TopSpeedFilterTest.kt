package com.cecilko.snowspeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TopSpeedFilterTest {
    private val filter = TopSpeedFilter()
    private fun add(second: Int, speed: Double, accuracy: Double? = 5.0, speedAccuracy: Double? = 0.5) =
        filter.add(second * 1000L, speed, accuracy, speedAccuracy)

    @Test fun `first reading is shown but not saved`() {
        val r = add(0, 15.0)!!
        assertEquals(15.0, r.current, 0.0)
        assertNull(r.confirmed)
    }

    @Test fun `lone spike never becomes the top speed`() {
        val top = listOf(10.0, 11.0, 45.0, 11.5, 10.0).mapIndexedNotNull { i, s -> add(i, s)?.confirmed }.max()
        assertEquals(11.5, top, 0.0)
    }

    @Test fun `sustained speed is saved`() {
        add(0, 20.0)
        assertEquals(20.0, add(1, 21.0)!!.confirmed!!, 0.0)
    }

    @Test fun `inaccurate and impossible readings are ignored`() {
        assertNull(add(0, 15.0, accuracy = 60.0, speedAccuracy = null))
        assertNull(add(1, 15.0, accuracy = null))
        assertNull(add(2, 15.0, speedAccuracy = 9.0))
        assertNull(add(3, 120.0))
        assertNull(add(4, Double.NaN))
    }

    @Test fun `weak pocket signal still records`() {
        add(0, 20.0, accuracy = 70.0, speedAccuracy = 2.0)
        assertEquals(20.0, add(6, 21.0, accuracy = 70.0, speedAccuracy = 2.0)!!.confirmed!!, 0.0)
    }

    @Test fun `missing speed accuracy is accepted`() {
        assertNotNull(add(0, 15.0, speedAccuracy = null))
    }

    @Test fun `readings far apart do not confirm each other`() {
        add(0, 20.0)
        assertNull(add(11, 20.0)!!.confirmed)
    }

    @Test fun `standing still reads as zero`() {
        add(0, 0.4)
        val r = add(1, 0.4)!!
        assertEquals(0.0, r.current, 0.0)
        assertNull(r.confirmed)
    }
}
