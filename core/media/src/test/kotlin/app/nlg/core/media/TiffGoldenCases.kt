package app.nlg.core.media

/** Cases for the byte comparison of the TIFF writers (reference generated before the merge into TiffWriter). */
internal object TiffGoldenCases {
    val exif: Map<String, Exif.Info> = mapOf(
        "exif_minimal" to Exif.Info(),
        "exif_full" to Exif.Info(make = "Google", model = "Pixel 9 Pro", dateTime = "2026:11:18 21:04:05",
            exposureNs = 8_333_333L, iso = 320, displayP3 = true,
            location = Exif.Location(48.137154, 11.576124, 519.4, 1_700_000_000_000L),
            description = "Bright 400 · Scan „warm“ −1"),
        "exif_south_west" to Exif.Info(make = "X", model = "Ab", dateTime = "2026:01:02 03:04:05", exposureNs = 1_000_000_000L,
            iso = 50, location = Exif.Location(-33.8688, -151.2093, -12.25)),
        "exif_no_altitude" to Exif.Info(model = "odd", location = Exif.Location(0.0, 0.0), description = "a"),
    )

    /** Width, height, tile sizes (also odd ones). */
    val dng: Map<String, Triple<Int, Int, IntArray>> = mapOf(
        "dng_one_tile" to Triple(100, 80, intArrayOf(1234)),
        "dng_odd_tiles" to Triple(600, 300, intArrayOf(5001, 4000, 3999, 17, 2, 1)),
        "dng_large" to Triple(6000, 4000, IntArray(24 * 16) { 20_000 + it * 7 }),
    )
}
