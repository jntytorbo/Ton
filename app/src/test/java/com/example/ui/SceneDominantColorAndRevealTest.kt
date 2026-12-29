package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.SettingsEntity
import com.example.ui.components.SceneDominantColorExtractor
import com.example.ui.theme.GoonyThemePalette
import com.example.util.CloudBackupCodec
import com.example.util.VaultUiPreferences
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SceneDominantColorAndRevealTest {

    @Test
    fun extractor_prefersDominantChromaticRegionOverBlackLetterboxing() {
        val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        for (y in 0 until 48) {
            for (x in 0 until 48) {
                val color = if (y < 8 || y >= 40) {
                    AndroidColor.BLACK
                } else {
                    AndroidColor.rgb(200, 48, 62)
                }
                bitmap.setPixel(x, y, color)
            }
        }
        val extracted = SceneDominantColorExtractor.extractDominantColorFromBitmap(bitmap)
        assertNotNull(extracted)
        val r = AndroidColor.red(extracted!!)
        val g = AndroidColor.green(extracted)
        val b = AndroidColor.blue(extracted)
        assertTrue("Expected red-dominant color, got ($r,$g,$b)", r > g + 60 && r > b + 60)

        val darkPalette = SceneDominantColorExtractor.buildPalette(Color(extracted), GoonyThemePalette.Dark)
        assertTrue(darkPalette.isExtracted)
        assertTrue(darkPalette.headerColor.red > darkPalette.headerColor.blue)

        val lightPalette = SceneDominantColorExtractor.buildPalette(Color(extracted), GoonyThemePalette.Light)
        assertTrue(lightPalette.isExtracted)
        assertTrue(lightPalette.headerColor.red > 0.7f)
    }

    @Test
    fun migration51To52_addsSceneDetailsDominantColorColumnWithDefaultFalse() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(51) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE app_settings (id INTEGER NOT NULL PRIMARY KEY, currentTheme TEXT NOT NULL DEFAULT 'Dark')")
                    db.execSQL("INSERT INTO app_settings (id, currentTheme) VALUES (1, 'Dark')")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            AppDatabase.MIGRATION_51_52.migrate(db)
            db.query("SELECT sceneDetailsDominantColor FROM app_settings WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        } finally {
            db.close()
            helper.close()
        }
    }

    @Test
    fun cloudBackupCodec_roundTripsSceneDetailsDominantColorAndOmitsDefault() {
        val defaultEncoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            settings = SettingsEntity(sceneDetailsDominantColor = false),
            compress = false
        )
        assertFalse(defaultEncoded.payload.contains("\"sddc\""))
        assertFalse(CloudBackupCodec.decode(defaultEncoded.payload).getOrThrow().settings!!.sceneDetailsDominantColor)

        val enabledEncoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            settings = SettingsEntity(sceneDetailsDominantColor = true),
            compress = false
        )
        assertTrue(enabledEncoded.payload.contains("\"sddc\":true"))
        assertTrue(CloudBackupCodec.decode(enabledEncoded.payload).getOrThrow().settings!!.sceneDetailsDominantColor)
    }

    @Test
    fun extractor_logoModeExtractsWideThinAntiAliasedStrokeOverBakedBlackBorder() {
        val w = 96
        val h = 24
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = when {
                    // Solid opaque baked-in black bounding box around logo perimeter
                    y < 8 || y >= 16 || x < 6 || x >= w - 6 -> AndroidColor.BLACK
                    // Thin horizontal blue stroke in the middle with anti-aliased edges
                    y == 10 || y == 13 -> AndroidColor.argb(120, 0, 145, 255)
                    y in 11..12 -> AndroidColor.rgb(0, 145, 255)
                    else -> AndroidColor.BLACK
                }
                bitmap.setPixel(x, y, px)
            }
        }
        val extracted = SceneDominantColorExtractor.extractDominantColorFromBitmap(bitmap, isLogoMode = true)
        assertNotNull(extracted)
        val r = AndroidColor.red(extracted!!)
        val b = AndroidColor.blue(extracted)
        assertTrue("Expected vibrant blue logo ink over baked black box, got r=$r b=$b", b > r + 120)
    }

    @Test
    fun extractor_monochromeWhiteAndBlackLogosProduceNeutralPaletteWithoutFakeRed() {
        // Pure white transparent PNG logo
        val whiteLogo = Bitmap.createBitmap(96, 24, Bitmap.Config.ARGB_8888)
        whiteLogo.eraseColor(AndroidColor.TRANSPARENT)
        for (y in 8 until 16) {
            for (x in 12 until 84) {
                whiteLogo.setPixel(x, y, AndroidColor.WHITE)
            }
        }
        val whiteExtracted = SceneDominantColorExtractor.extractDominantColorFromBitmap(whiteLogo, isLogoMode = true)
        assertNotNull("Pure white transparent logo should return monochrome color instead of null", whiteExtracted)
        val darkWhitePalette = SceneDominantColorExtractor.buildPalette(Color(whiteExtracted!!), GoonyThemePalette.Dark)
        assertTrue(darkWhitePalette.isExtracted)
        assertTrue(
            "Pure white logo must remain neutral gray/slate, not turn fake red",
            abs(darkWhitePalette.headerColor.red - darkWhitePalette.headerColor.blue) < 0.04f
        )
        assertTrue(
            abs(darkWhitePalette.actionAccentColor.red - darkWhitePalette.actionAccentColor.blue) < 0.04f
        )

        // Pure black transparent PNG logo on AMOLED
        val blackLogo = Bitmap.createBitmap(96, 24, Bitmap.Config.ARGB_8888)
        blackLogo.eraseColor(AndroidColor.TRANSPARENT)
        for (y in 8 until 16) {
            for (x in 12 until 84) {
                blackLogo.setPixel(x, y, AndroidColor.BLACK)
            }
        }
        val blackExtracted = SceneDominantColorExtractor.extractDominantColorFromBitmap(blackLogo, isLogoMode = true)
        assertNotNull("Pure black transparent logo should return monochrome color instead of null", blackExtracted)
        val amoledBlackPalette = SceneDominantColorExtractor.buildPalette(Color(blackExtracted!!), GoonyThemePalette.Amoled)
        assertTrue(amoledBlackPalette.isExtracted)
        assertEquals(GoonyThemePalette.Amoled.bg, amoledBlackPalette.bottomBackdropColor)
        assertTrue(abs(amoledBlackPalette.headerColor.red - amoledBlackPalette.headerColor.blue) < 0.04f)
    }

    @Test
    fun buildPalette_amoledTrueBlackAndBrightYellowContrastGuarantees() {
        val brightYellow = Color(1f, 0.94f, 0.16f)

        val amoledPalette = SceneDominantColorExtractor.buildPalette(brightYellow, GoonyThemePalette.Amoled)
        assertTrue(amoledPalette.isExtracted)
        assertEquals(GoonyThemePalette.Amoled.bg, amoledPalette.bottomBackdropColor)
        assertTrue(
            "AMOLED header must stay dark enough for white text (lum=${amoledPalette.headerColor.luminance()})",
            amoledPalette.headerColor.luminance() <= 0.08f
        )
        assertTrue(
            "AMOLED top backdrop contrast must exceed WCAG AA",
            contrastRatio(amoledPalette.onContainerColor, amoledPalette.topBackdropColor) >= 4.5f
        )

        val lightPalette = SceneDominantColorExtractor.buildPalette(brightYellow, GoonyThemePalette.Light)
        assertTrue(lightPalette.isExtracted)
        assertTrue(
            "Light mode actionAccentColor must keep WCAG AA contrast against top backdrop",
            contrastRatio(lightPalette.actionAccentColor, lightPalette.topBackdropColor) >= 4.5f
        )
    }

    @Test
    fun cloudBackupCodec_roundTripsDominantSourceAndPlayButtonPreferences() {
        val defaultEncoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            uiPrefs = VaultUiPreferences(),
            compress = false
        )
        assertFalse(defaultEncoded.payload.contains("\"sdc\""))
        assertFalse(defaultEncoded.payload.contains("\"sdpb\""))

        val customEncoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            uiPrefs = VaultUiPreferences(
                sceneDetailsDominantSource = "studio_logo",
                sceneDetailsDominantPlayButton = false
            ),
            compress = false
        )
        assertTrue(customEncoded.payload.contains("\"sdc\":\"studio_logo\""))
        assertTrue(customEncoded.payload.contains("\"sdpb\":false"))

        val decodedUi = CloudBackupCodec.decode(customEncoded.payload).getOrThrow().uiPrefs!!
        assertEquals("studio_logo", decodedUi.sceneDetailsDominantSource)
        assertFalse(decodedUi.sceneDetailsDominantPlayButton)
    }

    private fun contrastRatio(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        val lighter = max(la, lb)
        val darker = min(la, lb)
        return (lighter + 0.05f) / (darker + 0.05f)
    }
}
