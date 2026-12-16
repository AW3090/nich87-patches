package app.voidhack.patches.applemusic

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter

private const val SECTION = "Lcom/apple/android/music/library/model/LibrarySections;"
private const val STATE = "Lcom/apple/android/music/library/model/LibraryState;"
private const val LIBRARY = "Lcom/apple/android/music/library3/"
private const val ROW = "Lapp/voidhack/extension/applemusic/library/RecommendationRow;"
private const val OBJECT = "Ljava/lang/Object;"

private object LibrarySectionRow : Fingerprint(
    returnType = "V",
    filters = listOf(methodCall(definingClass = SECTION, name = "getIconResource", returnType = "I")),
    custom = { method, _ -> method.parameterTypes.size == 6 &&
        method.parameterTypes[1] == SECTION && method.parameterTypes[2] == STATE },
)

private class LibrarySlot(type: String) : Fingerprint(
    definingClass = type,
    name = "invoke",
    parameters = List(3) { OBJECT },
    returnType = OBJECT,
)

@Suppress("unused")
val musicRecommendationsPatch = bytecodePatch(
    name = "Music recommendations",
    description = "Adds a Library section with Apple Music songs picked from listening history, favorite genres and related artists.",
    default = false,
) {
    dependsOn(appleMusicLibraryBindings, settingsStrings("recommendations", "strings"))
    compatibleWith(appleMusicCompatibility)

    execute {
        val beta = packageMetadata.versionName == APPLE_MUSIC_710_BETA
        val row = LibrarySectionRow.method
        val callback = row.parameterTypes[3]
        val composer = row.parameterTypes[4]
        val fragment = mutableClassDefBy("${LIBRARY}LibraryComposeContentFragment;")
        fragment.methods.single { it.name == "PageContent" && it.parameterTypes.first() == composer }
            .addInstruction(0, "invoke-static/range {p0 .. p0}, $ROW->attach($OBJECT)V")

        // Render a standalone section using Apple's row. Keep it out of the serialized
        // category order, drag indices, download filters and playlist picker.
        val sections = mutableClassDefBy(SECTION)
        check(sections.methods.any { it.name == "<init>" &&
            it.parameterTypes.joinToString("") == "Ljava/lang/String;IIILjava/lang/String;I" })
        val render = ImmutableMethod(SECTION, "voidhackRecommendations",
            listOf(ImmutableMethodParameter(OBJECT, null, null)), "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value, null, null,
            MutableMethodImplementation(8)).toMutable()
        render.addInstructions(0, """
            invoke-static {}, $ROW->titleId()I
            move-result v3
            if-eqz v3, :done
            new-instance v0, $SECTION
            const-string v1, "VOIDHACK_RECOMMENDATIONS"
            const/4 v2, 0x0
            const/4 v4, -0x1
            const-string v5, "recommendations"
            sget-object v6, $SECTION->MADEFORYOU:$SECTION
            invoke-virtual {v6}, $SECTION->getIconResource()I
            move-result v6
            invoke-direct/range {v0 .. v6}, $SECTION-><init>(Ljava/lang/String;IIILjava/lang/String;I)V
            move-object v1, v0
            const/4 v0, 0x0
            sget-object v2, $STATE->NORMAL:$STATE
            invoke-static {}, $ROW->action()$OBJECT
            move-result-object v3
            if-eqz v3, :done
            check-cast v3, $callback
            move-object v4, p0
            check-cast v4, $composer
            const/4 v5, 0x0
            invoke-static/range {v0 .. v5}, $row
            :done
            return-void
        """)
        sections.methods.add(render)

        // The library grid always reserves a full-width item above the editable rows.
        val slot = LibrarySlot(if (beta) "Leab;" else "${LIBRARY}LibraryComposeContentFragment\$e;").method
        val (index, instruction) = slot.instructions.withIndex().single { (_, insn) ->
            val method = (insn as? ReferenceInstruction)?.reference as? MethodReference
            method?.parameterTypes?.let { it.size == 5 && it[0] == STATE && it[3] == composer } == true
        }
        val call = instruction as FiveRegisterInstruction
        slot.addInstructionsWithLabels(index + 1, """
            sget-object v${call.registerG}, $STATE->NORMAL:$STATE
            if-ne v${call.registerC}, v${call.registerG}, :skip
            invoke-static {v${call.registerF}}, $render
        """, ExternalLabel("skip", slot.instructions[index + 1]))

        // Apple uses a separate LazyColumn when a subscription is unavailable.
        val guest = when {
            beta -> "Lklb;"
            uses701LibraryBindings(packageMetadata.versionName) -> "${LIBRARY}g1;"
            else -> "${LIBRARY}Z0;"
        }
        LibrarySlot(guest).method.addInstruction(0, "invoke-static/range {p2 .. p2}, $render")
    }
}
