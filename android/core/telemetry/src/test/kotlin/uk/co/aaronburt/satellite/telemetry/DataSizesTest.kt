package uk.co.aaronburt.satellite.telemetry

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DataSizesTest {

    @Test
    fun `bytes become decimal gigabytes with two decimals`() {
        assertEquals("181.39", DataSizes.gigabytes(181_390_123_008))
        assertEquals("1.00", DataSizes.gigabytes(1_000_000_000))
        assertEquals("0.00", DataSizes.gigabytes(0))
        assertEquals("0.01", DataSizes.gigabytes(5_000_000))
    }

    @Test
    fun `rounds half up and never goes negative`() {
        assertEquals("1.24", DataSizes.gigabytes(1_235_000_000))
        assertEquals("0.00", DataSizes.gigabytes(-5))
    }

    @Test
    fun `uses a dot whatever the device language`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("181.39", DataSizes.gigabytes(181_390_123_008))
        } finally {
            Locale.setDefault(previous)
        }
    }
}
