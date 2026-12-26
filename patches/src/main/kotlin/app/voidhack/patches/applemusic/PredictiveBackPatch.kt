package app.voidhack.patches.applemusic

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import org.w3c.dom.Element

private const val EXT = "Lapp/voidhack/extension/applemusic/predictiveback/PredictiveBack;"
private const val MUSIC = "Lcom/apple/android/music/"
// Hook base classes for pages that inherit onViewCreated, including Settings.
// The extension decides which pages participate.
private val PAGES = listOf(
    "${MUSIC}common/BaseActivityFragment;",
    // Settings and fragments that inherit onViewCreated.
    "${MUSIC}settings2/fragment/SettingsFragment;",
    "Landroidx/fragment/app/Fragment;",
    "${MUSIC}collection2/fragment/AlbumPageFragment;",
    "${MUSIC}collection/mediaapi/fragment/AlbumFragment;",
    "${MUSIC}collection/mediaapi/fragment/PlaylistFragment;",
    "${MUSIC}collection/mediaapi/fragment/PlaylistEditFragment;",
    "${MUSIC}profiles2/ArtistFragment;",
    "${MUSIC}profiles2/ArtistInfoFragment;",
    "${MUSIC}profiles/CuratorLabelFragment;",
    "${MUSIC}songcredits2/SongCreditsFragment;",
    "${MUSIC}concerts/ConcertDetailsFragment;",
    "${MUSIC}social/fragments/SocialProfileFragment;",
    "${MUSIC}browse/TopChartsFragment;",
    "${MUSIC}browse/TopChartRoomFragment;",
    "${MUSIC}groupings/EditorialGroupingViewFragment;",
    "${MUSIC}room/RoomFragment;",
    "${MUSIC}room/IdRoomFragment;",
    "${MUSIC}room/PathRoomFragment;",
    "${MUSIC}room/PaginatedPathRoomFragment;",
    "${MUSIC}room/MultiRoomFragment;",
    "${MUSIC}room2/PathRoomFragment;",
    "${MUSIC}listennow/ListenNowRoomFragment;",
    "${MUSIC}social/fragments/SocialProfileRoomFragment;",
    "${MUSIC}social/fragments/SocialProfileFollowRequestsFragment;",
    "${MUSIC}replayinapp/ReplayRoomFragment;",
    "${MUSIC}concerts/ArtistConcertRoomFragment;",
    "${MUSIC}concerts/ConcertHubFragment;",
    "${MUSIC}concerts/ConcertHubRoomFragment;",
    "${MUSIC}concerts/ConcertHubLocationPickerFragment;",
    "${MUSIC}library/fragments/LibraryDetailsFragment;",
    "${MUSIC}library/fragments/LibraryRecentlyAddedFragment;",
    "${MUSIC}library/fragments/LibraryShowsDetailBaseFragment;",
    "${MUSIC}library/fragments/LibraryShowsDetailFragment;",
    "${MUSIC}library3/LibraryDownloadsComposeContentFragment;",
    "${MUSIC}shows/ShowsFragment;",
    "${MUSIC}radio3/RadioScheduleFragment;",
    "${MUSIC}video/VideoDetailFragment;",
    "${MUSIC}lyrics/StaticLyricsFragment;",
    "${MUSIC}profiles/GenericProfileFragment;",
    "${MUSIC}collection/mediaapi/fragment/CollaboratorsFragment;",
    "${MUSIC}collection/mediaapi/fragment/SelectPlaylistFragment;",
    "${MUSIC}collection/mediaapi/fragment/PlaylistEditCoverFragment;",
    "${MUSIC}download/fragment/DownloadingFragment;",
    "${MUSIC}amplify/AmplifyRedeemCodeFragment;",
)

// Android 14 and 15 require activities to opt in to receive gesture progress.
private val predictiveBackManifest = resourcePatch {
    execute {
        document("AndroidManifest.xml").use { manifest ->
            val activities = manifest.getElementsByTagName("activity")
            var found = 0
            for (index in 0 until activities.length) {
                val activity = activities.item(index) as Element
                val name = activity.getAttribute("android:name")
                // Apple Music 7.1.0 activities do not override onBackPressed or onKeyDown,
                // so they can use the system's predictive back gestures.
                if (name.startsWith("com.apple.android.music.")) {
                    activity.setAttribute("android:enableOnBackInvokedCallback", "true")
                }
                if (name.endsWith(".MainActivity")) found++
            }
            check(found > 0) { "Apple Music main activity not found" }
        }
    }
}

// On-device patching can check the Android version at runtime.
// Use reflection for JVM compatibility and default to false for desktop patching and listing.
private val runningOnAndroid14 = runCatching {
    Class.forName("android.os.Build\$VERSION").getField("SDK_INT").getInt(null) >= 34
}.getOrDefault(false)

@Suppress("unused")
val predictiveBackPatch = bytecodePatch(
    name = "Predictive back gesture",
    description = "Enables Android's predictive back and makes album and playlist pages follow your finger when swiping back (Android 14+).",
    default = runningOnAndroid14,
) {
    compatibleWith(appleMusicCompatibility)
    extendWith("extensions/extension.mpe")
    dependsOn(appleMusicSettingsPatch, appleMusicLibraryBindings, predictiveBackManifest)

    execute {
        var hooks = 0
        // Find the nearest implementation of onViewCreated. Obfuscated base classes
        // may skip the call to Fragment.onViewCreated.
        val targets = linkedSetOf<String>()
        PAGES.forEach { page ->
            var type: String? = page
            while (type != null) {
                val definition = classDefByOrNull(type) ?: break
                if (definition.methods.any { it.name == "onViewCreated" && it.parameterTypes.size == 2 }) {
                    targets.add(definition.type)
                    break
                }
                type = definition.superclass
            }
        }
        targets.map { mutableClassDefBy(it) }.forEach { page ->
            page.methods.first { it.name == "onViewCreated" && it.parameterTypes.size == 2 }
                .addInstruction(
                    0,
                    "invoke-static/range {p0 .. p1}, $EXT->opened(Ljava/lang/Object;Landroid/view/View;)V",
                )
            hooks++
        }
        check(hooks > 0) { "No page fragment found" }

        mutableClassDefBy("${MUSIC}AppleMusicApplication;")
            .methods.first { it.name == "onCreate" }
            .addInstruction(0, "invoke-static/range {p0 .. p0}, $EXT->init(Landroid/app/Application;)V")
    }
}
