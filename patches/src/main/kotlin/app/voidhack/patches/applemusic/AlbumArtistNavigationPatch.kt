package app.voidhack.patches.applemusic

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter

private const val MEDIA_ENTITY = "Lcom/apple/android/music/mediaapi/models/MediaEntity;"
private const val MEDIA_ENTITY_ARRAY = "[Lcom/apple/android/music/mediaapi/models/MediaEntity;"
private const val ALBUM = "Lcom/apple/android/music/mediaapi/models/Album;"
private const val ATTRIBUTES = "Lcom/apple/android/music/mediaapi/models/internals/Attributes;"
private const val RELATIONSHIP = "Lcom/apple/android/music/mediaapi/models/internals/Relationship;"
private const val LIBRARY_ATTRIBUTES = "Lcom/apple/android/music/mediaapi/models/internals/LibraryAttributes;"
private const val SONG_LIBRARY_ATTRIBUTES = "Lcom/apple/android/music/mediaapi/models/internals/SongLibraryAttributes;"
private const val ITEM_LIBRARY_ATTRIBUTES = "Lcom/apple/android/music/mediaapi/models/internals/ItemLibraryAttributes;"
private const val BASE_CONTENT_ITEM = "Lcom/apple/android/music/model/BaseContentItem;"
private const val STRING = "Ljava/lang/String;"
private const val VIEW = "Landroid/view/View;"
private const val RESOLVER = "voidhackResolveAlbumArtistId"

private fun Instruction.call() = (this as? ReferenceInstruction)?.reference as? MethodReference

private class AlbumArtistClick(
    definingClass: String,
    methodName: String,
) : Fingerprint(
    definingClass = definingClass,
    name = methodName,
    parameters = listOf(MEDIA_ENTITY, VIEW),
    returnType = "V",
)

private val albumArtistClicks = listOf(
    AlbumArtistClick("Lcom/apple/android/music/common/w0;", "A"),
    AlbumArtistClick("Lcom/apple/android/music/common/t0;", "A"),
    AlbumArtistClick("Lz5d;", "y"),
    AlbumArtistClick("Le7d;", "y"),
)

private fun MutableClass.addAlbumArtistResolver(): MutableMethod {
    val method = ImmutableMethod(
        type,
        RESOLVER,
        listOf(
            ImmutableMethodParameter(MEDIA_ENTITY, null, null),
            ImmutableMethodParameter(STRING, null, null),
        ),
        STRING,
        AccessFlags.PRIVATE.value,
        null,
        null,
        MutableMethodImplementation(15),
    ).toMutable()
    method.addInstructionsWithLabels(0, """
        # Keep Apple's ID when it is already usable.
        if-eqz p2, :resolve
        invoke-virtual {p2}, Ljava/lang/String;->isEmpty()Z
        move-result v0
        if-eqz v0, :return_candidate

        :resolve
        # The album relationship is the authoritative catalog source. Some
        # responses keep the relationship key while returning an empty entity
        # list, so inspect every entity instead of only checking containsKey.
        invoke-virtual {p1}, $MEDIA_ENTITY->getRelationships()Ljava/util/Map;
        move-result-object v0
        if-eqz v0, :tracks
        const-string v1, "artists"
        invoke-interface {v0, v1}, Ljava/util/Map;->get(Ljava/lang/Object;)Ljava/lang/Object;
        move-result-object v0
        check-cast v0, $RELATIONSHIP
        if-eqz v0, :tracks
        invoke-virtual {v0}, $RELATIONSHIP->getEntities()$MEDIA_ENTITY_ARRAY
        move-result-object v0
        if-eqz v0, :tracks
        array-length v1, v0
        const/4 v2, 0x0
        :artist_loop
        if-ge v2, v1, :tracks
        aget-object v3, v0, v2
        if-eqz v3, :artist_next
        invoke-virtual {v3}, $MEDIA_ENTITY->getId()$STRING
        move-result-object v4
        if-eqz v4, :artist_next
        invoke-virtual {v4}, Ljava/lang/String;->isEmpty()Z
        move-result v5
        if-eqz v5, :return_resolved
        :artist_next
        add-int/lit8 v2, v2, 0x1
        goto :artist_loop

        :tracks
        check-cast p1, $ALBUM
        invoke-virtual {p1}, $ALBUM->getTrackEntities()$MEDIA_ENTITY_ARRAY
        move-result-object v0
        if-eqz v0, :return_null
        array-length v1, v0
        const/4 v2, 0x0

        # Match track metadata to the album artist when it is available. This
        # avoids borrowing an unrelated artist from compilations.
        invoke-virtual {p1}, $MEDIA_ENTITY->getAttributes()$ATTRIBUTES
        move-result-object v6
        if-eqz v6, :track_loop
        invoke-virtual {v6}, $ATTRIBUTES->getArtistName()$STRING
        move-result-object v6

        :track_loop
        if-ge v2, v1, :return_null
        aget-object v3, v0, v2
        if-eqz v3, :track_next
        invoke-virtual {v3}, $MEDIA_ENTITY->getLibraryAttributes()$LIBRARY_ATTRIBUTES
        move-result-object v4
        instance-of v5, v4, $SONG_LIBRARY_ATTRIBUTES
        if-eqz v5, :track_next
        if-eqz v6, :track_id
        invoke-virtual {v3}, $MEDIA_ENTITY->getAttributes()$ATTRIBUTES
        move-result-object v7
        if-eqz v7, :track_next
        invoke-virtual {v7}, $ATTRIBUTES->getArtistName()$STRING
        move-result-object v7
        if-eqz v7, :track_next
        invoke-virtual {v6, v7}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
        move-result v8
        if-eqz v8, :track_next
        :track_id
        check-cast v4, $SONG_LIBRARY_ATTRIBUTES
        invoke-virtual {v4}, $ITEM_LIBRARY_ATTRIBUTES->getArtistId()$STRING
        move-result-object v4
        if-eqz v4, :track_next
        invoke-virtual {v4}, Ljava/lang/String;->isEmpty()Z
        move-result v5
        if-eqz v5, :return_resolved
        :track_next
        add-int/lit8 v2, v2, 0x1
        goto :track_loop

        :return_candidate
        return-object p2
        :return_resolved
        return-object v4
        :return_null
        const/4 v0, 0x0
        return-object v0
    """)
    methods.add(method)
    return method
}

private fun Instruction.callArgument(index: Int): Int {
    return when (this) {
        is RegisterRangeInstruction -> startRegister + index
        is FiveRegisterInstruction -> when (index) {
            0 -> registerC
            1 -> registerD
            2 -> registerE
            3 -> registerF
            4 -> registerG
            else -> error("Unexpected invoke argument index $index")
        }
        is TwoRegisterInstruction -> when (index) {
            0 -> registerA
            1 -> registerB
            else -> error("Unexpected invoke argument index $index")
        }
        else -> error("Unexpected invoke instruction format for argument $index")
    }
}

private fun BytecodePatchContext.patchAlbumArtistNavigation() {
    val click = albumArtistClicks.firstNotNullOfOrNull { it.methodOrNull }
        ?: error("Album artist click method was not found in this Apple Music version")
    val owner = mutableClassDefBy(click.definingClass)
    check(owner.methods.none { it.name == RESOLVER }) { "Album artist resolver was already added" }
    val resolver = owner.addAlbumArtistResolver()

    val setId = click.instructions.withIndex().last { (_, instruction) ->
        val call = instruction.call()
        call?.definingClass == BASE_CONTENT_ITEM &&
            call.name == "setId" &&
            call.parameterTypes == listOf(STRING) &&
            call.returnType == "V"
    }
    val candidate = setId.value.callArgument(1)
    click.addInstructionsWithLabels(setId.index, """
        invoke-direct {p0, p1, v$candidate}, $resolver
        move-result-object v$candidate
    """)
}

@Suppress("unused")
val albumArtistNavigationPatch = bytecodePatch(
    name = "Fix album artist navigation",
    description = "Recovers the artist ID for album headers when Apple Music returns incomplete artist relationships, so tapping the artist name consistently opens the artist profile.",
    default = true,
) {
    compatibleWith(appleMusicCompatibility)
    execute { patchAlbumArtistNavigation() }
}
