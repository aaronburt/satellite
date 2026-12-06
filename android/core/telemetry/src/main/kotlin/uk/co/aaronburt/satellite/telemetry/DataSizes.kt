package uk.co.aaronburt.satellite.telemetry

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Converts byte counts into the unit the size sensors are published in.
 *
 * Home Assistant's `data_size` device class takes a unit and converts the display for the user, so a
 * big raw byte count ("181390123008 B") is unreadable on a dashboard while gigabytes are not.
 */
object DataSizes {

    /** The `unit_of_measurement` of the size sensors. Decimal gigabytes, as Android and Home Assistant use. */
    const val UNIT = "GB"

    private const val BYTES_PER_GB = 1_000_000_000L
    private const val DECIMALS = 2

    /**
     * [bytes] in gigabytes, rounded to two decimals, as plain text with a `.` separator ("181.39"):
     * Home Assistant parses it as a number whatever the phone's locale.
     */
    fun gigabytes(bytes: Long): String = BigDecimal(
        bytes.coerceAtLeast(0)
    ).divide(BigDecimal(BYTES_PER_GB), DECIMALS, RoundingMode.HALF_UP).toPlainString()
}
