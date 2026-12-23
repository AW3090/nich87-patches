package app.voidhack.patches.applemusic

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod

private const val SELECT_FRAGMENT =
    "Lcom/apple/android/music/collection/mediaapi/fragment/SelectPlaylistFragment;"
private const val SELECT_CONTROLLER =
    "Lcom/apple/android/music/collection/mediaapi/controller/SelectPlaylistPageController;"
private const val ENTITY = "Lcom/apple/android/music/mediaapi/models/MediaEntity;"
private const val DIALOG_CONTRACT =
    "Lcom/apple/android/music/collection/fragment/DialogHostFragment\$b;"
private const val DIALOG_ACTION =
    "Lcom/apple/android/music/collection/fragment/DialogHostFragment\$a;"
private const val OBJECT = "Ljava/lang/Object;"
private const val BOOLEAN = "Z"
private const val BUNDLE = "Landroid/os/Bundle;"
private const val VIEW = "Landroid/view/View;"
private const val MENU_ITEM = "Landroid/view/MenuItem;"
private const val DRAWABLE = "Landroid/graphics/drawable/Drawable;"
private const val BASE_FRAGMENT = "Lcom/apple/android/music/common/BaseActivityFragment;"
private const val HOOK = "Lapp/voidhack/extension/applemusic/library/MultiplePlaylistAdd;"

private fun StringReference.value() = string

private fun appString(instruction: Any): String? =
    ((instruction as? ReferenceInstruction)
        ?.reference as? StringReference)?.value()

private fun MutableClass.addMethod(
    name: String,
    parameters: List<String>,
    returnType: String,
    registers: Int,
    body: String,
) {
    val method = ImmutableMethod(
        type,
        name,
        parameters.map { com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PUBLIC.value,
        null,
        null,
        MutableMethodImplementation(registers),
    ).toMutable()
    method.addInstructions(0, body)
    methods.add(method)
}

private fun MutableClass.addMethodWithNativeFallback(
    name: String,
    parameters: List<String>,
    returnType: String,
    registers: Int,
    hookBody: String,
    nativeBody: String,
) {
    val method = ImmutableMethod(
        type,
        name,
        parameters.map { com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PUBLIC.value,
        null,
        null,
        MutableMethodImplementation(registers),
    ).toMutable()
    method.addInstructions(0, nativeBody)
    val nativeEntry = method.instructions.first()
    method.addInstructionsWithLabels(0, hookBody, ExternalLabel("native", nativeEntry))
    methods.add(method)
}

@Suppress("unused")
val multiplePlaylistAddPatch = bytecodePatch(
    name = "Add a song to multiple playlists",
    description = "Select multiple playlists in Apple's Add to Playlist screen and add the song to all selected playlists in order.",
    default = false,
) {
    compatibleWith(appleMusicCompatibility)
    extendWith("extensions/extension.mpe")

    execute {
        val fragment = mutableClassDefBy(SELECT_FRAGMENT)
        val select = fragment.methods.single { method ->
            method.parameterTypes == listOf(ENTITY) && method.returnType == "V" &&
                method.instructions.any { appString(it) == "intent_key_fragments_to_pop" }
        }
        val nativeSelectName = "voidhackNativeSelectPlaylist"
        check(fragment.methods.none { it.name == nativeSelectName })
        val originalSelectName = select.name
        select.name = nativeSelectName

        // Keep the native method available for unsupported add flows, folders and the
        // next item in a multi-playlist queue. The extension decides whether a row is
        // handled by the new picker and delegates everything else back here.
        fragment.addMethod(
            originalSelectName,
            listOf(ENTITY),
            "V",
            3,
            """
                invoke-static {p0, p1}, $HOOK->onPlaylistClicked($OBJECT$OBJECT)V
                return-void
            """,
        )

        // DialogHostFragment normally dispatches its check button through this
        // inherited callback. Keep the superclass path for unsupported add flows and
        // consume the button only while our single-song multi-selection is active.
        check(fragment.methods.none {
            it.name == "onOptionsItemSelected" && it.parameterTypes == listOf(MENU_ITEM)
        })
        fragment.addMethodWithNativeFallback(
            "onOptionsItemSelected",
            listOf(MENU_ITEM),
            BOOLEAN,
            3,
            """
                invoke-static {p0, p1}, $HOOK->onPositiveOptionClicked($OBJECT$OBJECT)$BOOLEAN
                move-result v0
                if-eqz v0, :native
                const/4 v0, 0x1
                return v0
            """,
            """
                invoke-super {p0, p1}, $BASE_FRAGMENT->onOptionsItemSelected($MENU_ITEM)$BOOLEAN
                move-result v0
                return v0
            """,
        )

        fragment.interfaces.add(DIALOG_CONTRACT)
        fragment.addMethod(
            "onActionItemClicked",
            listOf(DIALOG_ACTION),
            "V",
            2,
            """
                invoke-static {p0}, $HOOK->confirm($OBJECT)V
                return-void
            """,
        )
        fragment.addMethod(
            "getItemDrawable",
            emptyList(),
            DRAWABLE,
            2,
            """
                invoke-static {p0}, $HOOK->actionModeDrawable($OBJECT)$DRAWABLE
                move-result-object v0
                return-object v0
            """,
        )
        fragment.addMethod(
            "onDestroyActionMode",
            emptyList(),
            "V",
            1,
            """
                invoke-static {p0}, $HOOK->cancel($OBJECT)V
                return-void
            """,
        )

        val onViewCreated = fragment.methods.single {
            it.name == "onViewCreated" && it.parameterTypes == listOf(VIEW, BUNDLE) && it.returnType == "V"
        }
        val onViewCreatedSuper = onViewCreated.instructions.indexOfFirst { instruction ->
            val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
            reference?.definingClass == "Lcom/apple/android/music/common/BaseActivityFragment;" &&
                reference.name == "onViewCreated"
        }
        check(onViewCreatedSuper >= 0) { "SelectPlaylist onViewCreated super call was not found" }
        onViewCreated.addInstruction(
            onViewCreatedSuper + 1,
            "invoke-static {p0}, $HOOK->onViewCreated($OBJECT)V",
        )
        fragment.methods.single {
            it.name == "onDestroyView" && it.parameterTypes.isEmpty() && it.returnType == "V"
        }.addInstruction(0, "invoke-static {p0}, $HOOK->onDestroyView($OBJECT)V")

        // The row binding lambda runs for visible, recycled and searched rows. Updating
        // the indicator here keeps the selection state correct when RecyclerView reuses
        // a row or when the same playlist appears in Recents and All Playlists.
        val controller = mutableClassDefBy(SELECT_CONTROLLER)
        val bind = controller.methods.single { method ->
            method.returnType == "V" && method.parameterTypes.size == 6 &&
                method.parameterTypes[0] == ENTITY && method.parameterTypes[1] == SELECT_CONTROLLER &&
                method.parameterTypes[2] == "Landroidx/lifecycle/MutableLiveData;" &&
                method.parameterTypes.last() == "I" &&
                method.instructions.any {
                    val reference = (it as? ReferenceInstruction)?.reference as? MethodReference
                    reference?.name == "getPersistentId"
                }
        }
        check(bind.implementation!!.registerCount > bind.parameterTypes.size)
        val bindingFieldIndex = bind.instructions.indexOfFirst { instruction ->
            val reference = (instruction as? ReferenceInstruction)?.reference as? FieldReference
            reference?.type == "Landroidx/databinding/ViewDataBinding;" && reference.name == "a"
        }
        check(bindingFieldIndex >= 0) { "SelectPlaylist row binding field was not found" }
        val bindingRegister = (bind.instructions[bindingFieldIndex] as? TwoRegisterInstruction)
            ?.registerA ?: error("SelectPlaylist row binding register was not found")
        // The fourth parameter is the Epoxy holder. Its `a` field is the generated
        // DataBinding instance. Pass that value, rather than the holder, so the
        // extension can resolve the binding root on every supported version.
        bind.addInstruction(
            bindingFieldIndex + 1,
            "invoke-static {p0, v$bindingRegister}, $HOOK->onRowBound($OBJECT$OBJECT)V",
        )

        // SelectPlaylistFragment's add coroutine owns the native save operation. On an
        // intermediate success, start the next selected playlist and return Unit without
        // popping the picker. The final success follows Apple's original pop path.
        val coroutineType = select.instructions.mapNotNull { instruction ->
            (instruction as? ReferenceInstruction)
                ?.reference as? MethodReference
        }.firstOrNull { reference ->
            reference.name == "<init>" && reference.parameterTypes.contains(ENTITY) &&
                reference.definingClass.startsWith(SELECT_FRAGMENT.dropLast(1) + "$")
        }?.definingClass ?: error("SelectPlaylist add coroutine was not found")
        val coroutine = mutableClassDefBy(coroutineType)
        val resume = coroutine.methods.single { method ->
            method.name == "invokeSuspend" && method.returnType == OBJECT && method.instructions.any {
                val reference = (it as? ReferenceInstruction)?.reference
                    as? MethodReference
                reference?.name == "popFragmentsInAddToPlaylist"
            }
        }
        val popIndex = resume.instructions.indexOfFirst { instruction ->
            val reference = (instruction as? ReferenceInstruction)?.reference
                as? MethodReference
            reference?.name == "popFragmentsInAddToPlaylist"
        }
        check(popIndex >= 0) { "SelectPlaylist pop operation was not found" }
        val pop = resume.instructions[popIndex]
        val fragmentRegister = when (pop) {
            is FiveRegisterInstruction -> pop.registerC
            is RegisterRangeInstruction -> pop.startRegister
            else -> error("Unsupported popFragmentsInAddToPlaylist invoke format")
        }
        val booleanValueIndex = resume.instructions.indexOfLast { instruction ->
            val reference = (instruction as? ReferenceInstruction)?.reference
                as? MethodReference
            reference?.definingClass == "Ljava/lang/Boolean;" && reference.name == "booleanValue" &&
                resume.instructions.indexOf(instruction) < popIndex
        }
        check(booleanValueIndex >= 0) { "SelectPlaylist add result was not found" }
        val resultMove = resume.instructions[booleanValueIndex + 1] as? OneRegisterInstruction
        check(resultMove?.opcode == Opcode.MOVE_RESULT) { "SelectPlaylist add result register was not found" }
        val resultRegister = resultMove.registerA
        val branchIndex = (booleanValueIndex + 2 until popIndex).firstOrNull { index ->
            val instruction = resume.instructions[index]
            instruction.opcode == Opcode.IF_EQZ &&
                (instruction as OneRegisterInstruction).registerA == resultRegister
        }
        check(branchIndex != null) { "SelectPlaylist add result branch was not found" }
        // Handle both successful and failed native saves before Apple's existing branch.
        // Intermediate successes are consumed by the extension, while the final success
        // keeps the original pop path and failures leave only unfinished destinations
        // selected for a retry.
        resume.addInstructions(
            branchIndex,
            """
                invoke-static {v$fragmentRegister, v$resultRegister}, $HOOK->onNativeAddResult($OBJECT$BOOLEAN)$BOOLEAN
                move-result v$resultRegister
            """,
        )
    }
}
