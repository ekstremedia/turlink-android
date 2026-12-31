package no.turlink.app.ui.settings

import androidx.annotation.StringRes
import no.turlink.app.R

/** What a credit is for: the data and imagery the map draws, the typefaces and icons of the app, or a library it is built with. */
enum class CreditKind { MapData, Design, Library }

/**
 * One credit: who made it, the licence it is used under, where to read that licence, and (for the
 * map) the attribution line its licence asks to be shown.
 *
 * [name] and [attribution] are proper names and the wording the rights holders ask for, left as they
 * wrote them. [licence] and [usage] are our own words and are translated: a licence's name is a
 * string resource, even where it is the same in every language (an SPDX name), so that no
 * English is written in code.
 */
data class Credit(
    val name: String,
    @StringRes val licence: Int,
    val url: String,
    val kind: CreditKind,
    @StringRes val usage: Int? = null,
    val attribution: String? = null,
)

/**
 * Attribution for map sources, artwork and release dependencies. Keep map credits in sync with
 * the server's `docs/map-tiles.md`. `CreditsTest` checks each direct release dependency.
 */
object Credits {
    /**
     * What the credits on the map itself say of its sources (R42), in the rights holders' own words. The terrain is drawn by Outdoor's
     * hillshade and by the [contours] lines, also under Satellite; Esri's line is a text of the four languages (`map_credits_esri`).
     */
    fun onMap(
        satellite: Boolean,
        contours: Boolean,
    ): String {
        fun source(name: String) = all.first { it.name == name }
        val terrain = source("Mapterhorn").let { "${it.name} (${it.attribution})" }
        return listOfNotNull(
            source("OpenStreetMap contributors").attribution,
            source("OpenMapTiles").attribution,
            terrain.takeUnless { satellite && !contours },
        ).joinToString(" · ")
            // A narrow box breaks its lines: "©" stays with the name after it.
            .replace("© ", "©\u00A0")
    }

    val all: List<Credit> =
        listOf(
            Credit(
                name = "OpenStreetMap contributors",
                licence = R.string.credits_licence_odbl,
                url = "https://www.openstreetmap.org/copyright",
                kind = CreditKind.MapData,
                usage = R.string.credits_usage_osm,
                attribution = "© OpenStreetMap contributors",
            ),
            Credit(
                name = "OpenMapTiles",
                licence = R.string.credits_licence_openmaptiles,
                url = "https://openmaptiles.org/",
                kind = CreditKind.MapData,
                usage = R.string.credits_usage_openmaptiles,
                attribution = "© OpenMapTiles",
            ),
            Credit(
                name = "Natural Earth",
                licence = R.string.credits_licence_public_domain,
                url = "https://www.naturalearthdata.com/about/terms-of-use/",
                kind = CreditKind.MapData,
                usage = R.string.credits_usage_natural_earth,
            ),
            Credit(
                name = "Mapterhorn",
                licence = R.string.credits_licence_mapterhorn,
                url = "https://mapterhorn.com/attribution",
                kind = CreditKind.MapData,
                usage = R.string.credits_usage_terrain,
                attribution = "© Kartverket, Norwegian Polar Institute, Copernicus DEM",
            ),
            Credit(
                name = "Noto Sans",
                licence = R.string.credits_licence_ofl,
                url = "https://github.com/openmaptiles/fonts",
                kind = CreditKind.MapData,
                usage = R.string.credits_usage_glyphs,
            ),
            Credit(
                name = "Esri World Imagery",
                licence = R.string.credits_licence_esri,
                url = "https://www.esri.com/",
                kind = CreditKind.MapData,
                usage = R.string.credits_usage_satellite,
                attribution = "Tiles © Esri — Source: Esri, Vantor, Earthstar Geographics, and the GIS User Community",
            ),
            // The forecast's own credit is in its panel (R46), and the radar's in the map's credits while it is on (R54).
            Credit(
                name = "MET Norway",
                licence = R.string.credits_licence_met,
                url = "https://api.met.no/doc/License",
                kind = CreditKind.MapData,
                usage = R.string.credits_usage_met,
                attribution = "Data from MET Norway",
            ),
            // Bundled in the app, as turlink.no has them; the licence texts are in `assets/licences` (D62).
            Credit(
                name = "DM Sans",
                licence = R.string.credits_licence_ofl,
                url = "https://github.com/googlefonts/dm-fonts",
                kind = CreditKind.Design,
                usage = R.string.credits_usage_dm_sans,
                attribution = "Copyright 2014 The DM Sans Project Authors",
            ),
            Credit(
                name = "Manrope",
                licence = R.string.credits_licence_ofl,
                url = "https://github.com/googlefonts/manrope",
                kind = CreditKind.Design,
                usage = R.string.credits_usage_manrope,
                attribution = "Copyright 2018 The Manrope Project Authors",
            ),
            Credit(
                name = "Lucide",
                licence = R.string.credits_licence_isc,
                url = "https://lucide.dev/license",
                kind = CreditKind.Design,
                usage = R.string.credits_usage_lucide,
                attribution = "Copyright (c) 2026 Lucide Icons and Contributors. Copyright (c) 2013-present Cole Bemis (Feather).",
            ),
            Credit("MapLibre Native", R.string.credits_licence_bsd2, "https://github.com/maplibre/maplibre-native", CreditKind.Library),
            Credit(
                "AndroidX ExifInterface",
                R.string.credits_licence_apache,
                "https://developer.android.com/jetpack/androidx/releases/exifinterface",
                CreditKind.Library,
            ),
            Credit("libavif", R.string.credits_licence_bsd2, "https://github.com/AOMediaCodec/libavif", CreditKind.Library),
            Credit("ALTCHA", R.string.credits_licence_mit, "https://github.com/altcha-org/altcha-lib-java", CreditKind.Library),
            Credit("OkHttp", R.string.credits_licence_apache, "https://square.github.io/okhttp/", CreditKind.Library),
            Credit("Okio", R.string.credits_licence_apache, "https://square.github.io/okio/", CreditKind.Library),
            Credit("Kotlin", R.string.credits_licence_apache, "https://kotlinlang.org/", CreditKind.Library),
            Credit(
                "kotlinx.coroutines",
                R.string.credits_licence_apache,
                "https://github.com/Kotlin/kotlinx.coroutines",
                CreditKind.Library,
            ),
            Credit("Jetpack Compose", R.string.credits_licence_apache, "https://developer.android.com/jetpack/compose", CreditKind.Library),
            Credit(
                "AndroidX Core, AppCompat, Activity and Lifecycle",
                R.string.credits_licence_apache,
                "https://developer.android.com/jetpack/androidx",
                CreditKind.Library,
            ),
            Credit(
                "AndroidX Credentials",
                R.string.credits_licence_apache,
                "https://developer.android.com/jetpack/androidx/releases/credentials",
                CreditKind.Library,
            ),
            Credit(
                "Room",
                R.string.credits_licence_apache,
                "https://developer.android.com/jetpack/androidx/releases/room",
                CreditKind.Library,
            ),
            Credit(
                "WorkManager",
                R.string.credits_licence_apache,
                "https://developer.android.com/jetpack/androidx/releases/work",
                CreditKind.Library,
            ),
            Credit(
                "Google Play services",
                R.string.credits_licence_android_sdk,
                "https://developer.android.com/studio/terms",
                CreditKind.Library,
            ),
            // Brought by AndroidX Core's altitude tables, which are read with it (D45).
            Credit("Protocol Buffers", R.string.credits_licence_bsd3, "https://protobuf.dev/", CreditKind.Library),
            Credit("JNA", R.string.credits_licence_jna, "https://github.com/java-native-access/jna", CreditKind.Library),
        )
}
