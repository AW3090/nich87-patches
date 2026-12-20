package app.voidhack.patches.applemusic

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.fieldAccess
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.string
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod

private const val COLLECTION = "Lcom/apple/android/music/collection/mediaapi/"
private const val MODEL = "${COLLECTION}viewmodel/PlaylistViewModel;"
private const val CONTROLLER = "${COLLECTION}controller/PlaylistPageController;"
private const val BRIDGE = "Lapp/voidhack/extension/applemusic/library/SmartPlaylistResults;"
private const val OBJ = "Ljava/lang/Object;"
private const val BUNDLE = "Landroid/os/Bundle;"
private const val VIEW = "Landroid/view/View;"
private const val ENTITY = "Lcom/apple/android/music/mediaapi/models/MediaEntity;"

private fun MutableMethod.calls(owner: String, name: String) = instructions.indexOfFirst {
    val method = (it as? ReferenceInstruction)?.reference as? MethodReference
    method?.definingClass == owner && method.name == name
}

private fun MutableMethod.intercept(last: Int, call: String) {
    check(returnType == "V" && implementation!!.registerCount > parameterTypes.size + 1)
    addInstructionsWithLabels(0, """
        invoke-static/range {p0 .. p$last}, $BRIDGE->$call
        move-result v0
        if-eqz v0, :original
        return-void
    """, ExternalLabel("original", instructions.first()))
}

private const val LIST = "Lapp/voidhack/extension/applemusic/library/SmartPlaylistList;"
private const val LIBRARY = "Lcom/apple/android/music/library/"
private const val DETAILS = "${LIBRARY}LibraryDetailsViewModel;"
private const val SCREEN = "${LIBRARY}fragments/LibraryDetailsPageFragment;"
private const val ITEM = "Lcom/apple/android/music/model/CollectionItemView;"
private const val MENU = "Landroid/view/Menu;"
private const val MENU_ITEM = "Landroid/view/MenuItem;"
private const val LISTENER = "Landroid/view/View\$OnClickListener;"

private object PlaylistRowClick : Fingerprint(
    parameters = listOf("I", VIEW, ITEM),
    returnType = "V",
    filters = listOf(string("medialibrary_pid"),
        fieldAccess(definingClass = "${LIBRARY}model/LibrarySections;", name = "MADEFORYOU")),
)

private fun BytecodePatchContext.hookPlaylistList() {
    val model = mutableClassDefBy(DETAILS)
    val invalidate = model.methods.single { it.name == "invalidateStructureController" &&
        it.parameterTypes.size == 1 && it.returnType == "V" }
    val source = mutableClassDefBy(invalidate.parameterTypes.single().toString())
    check(source.methods.any { it.name == "<init>" && it.parameterTypes == listOf(
        "I", "Landroid/content/Context;", "Ljava/lang/String;", "Ljava/util/List;",
    ) })
    val search = model.fields.single { it.name == "searchWordFilter" && it.type == "Ljava/lang/String;" }
    invalidate.addInstructions(0, """
        iget-object v0, p0, $search
        invoke-static {p0, p1, v0}, $LIST->attach($OBJ${OBJ}Ljava/lang/String;)V
    """)
    val error = model.methods.single { it.name == "showError" && it.parameterTypes == listOf("I") }
    val current = model.fields.single { it.name == "dataSource" && it.type == source.type }
    val loading = model.fields.single { it.name == "isLoadInProgress" && it.type == "Z" }
    error.addInstructionsWithLabels(0, """
        const/4 v0, 0x3
        if-ne p1, v0, :original
        iget-object v0, p0, $search
        iget-object v1, p0, $current
        invoke-static {p0, v1, v0}, $LIST->shouldSuppressEmptyError($OBJ${OBJ}Ljava/lang/String;)Z
        move-result v0
        if-eqz v0, :original
        const/4 v0, 0x0
        iput-boolean v0, p0, $loading
        invoke-virtual {p0, v0}, $DETAILS->showError(I)V
        return-void
    """, ExternalLabel("original", error.instructions.first()))

    // Native getItemCount reuses p0 for its header. Wrap it to preserve both return paths.
    val count = source.methods.single { it.name == "getItemCount" && it.parameterTypes.isEmpty() }
    val wrapper = ImmutableMethod(source.type, count.name, emptyList(), "I", count.accessFlags,
        null, null, MutableMethodImplementation(3)).toMutable()
    source.methods.remove(count)
    count.name = "voidhackNativeItemCount"
    source.methods.add(count)
    wrapper.addInstructions(0, """
        invoke-virtual {p0}, ${source.type}->${count.name}()I
        move-result v0
        invoke-static {p0}, $LIST->size($OBJ)I
        move-result v1
        add-int/2addr v0, v1
        return v0
    """)
    source.methods.add(wrapper)
    val item = source.methods.single { it.name == "getItemAtIndex" &&
        it.parameterTypes == listOf("I") && it.returnType == ITEM }
    item.addInstructionsWithLabels(0, """
        invoke-static {p0}, $LIST->size($OBJ)I
        move-result v0
        if-eqz v0, :original
        if-ltz p1, :original
        if-ge p1, v0, :native
        invoke-static {p0, p1}, $LIST->item(${OBJ}I)$OBJ
        move-result-object v0
        check-cast v0, $ITEM
        return-object v0
        :native
        sub-int/2addr p1, v0
    """, ExternalLabel("original", item.instructions.first()))
    source.methods.single { it.name == "release" && it.parameterTypes.isEmpty() }
        .addInstruction(0, "invoke-static {p0}, $LIST->release($OBJ)V")

    val click = PlaylistRowClick.method
    val longClick = mutableClassDefBy(click.definingClass).methods.single {
        it.parameterTypes == click.parameterTypes && it.returnType == "Z"
    }
    for ((method, action) in listOf(click to "onItemClick", longClick to "onItemLongClick")) {
        check(method.implementation!!.registerCount > 4)
        method.addInstructionsWithLabels(0, """
            invoke-static/range {p2 .. p3}, $LIST->$action($VIEW$OBJ)Z
            move-result v0
            if-eqz v0, :original
            ${if (method.returnType == "Z") "return v0" else "return-void"}
        """, ExternalLabel("original", method.instructions.first()))
    }

    val screen = mutableClassDefBy(SCREEN)
    val field = screen.fields.single { it.type == DETAILS }
    val prepare = screen.methods.single { it.name == "onPrepareOptionsMenu" && it.parameterTypes == listOf(MENU) }
    val base = prepare.calls(screen.superclass!!, "onPrepareOptionsMenu")
    check(base >= 0)
    prepare.addInstructions(base + 1, """
        iget-object v0, p0, $field
        invoke-static {p0, v0, p1}, $LIST->prepare($OBJ$OBJ$MENU)V
    """)
    val select = screen.methods.single { it.name == "onOptionsItemSelected" && it.parameterTypes == listOf(MENU_ITEM) }
    select.addInstructionsWithLabels(0, """
        iget-object v0, p0, $field
        invoke-static {p0, v0, p1}, $LIST->choose($OBJ$OBJ$MENU_ITEM)Z
        move-result v0
        if-eqz v0, :original
        return v0
    """, ExternalLabel("original", select.instructions.first()))
    val listener = mutableClassDefBy("${SCREEN.dropLast(1)}\$l;")
    val outer = listener.fields.single { it.type == SCREEN }
    val button = listener.methods.single { it.name == "onClick" && it.parameterTypes == listOf(VIEW) }
    button.addInstructionsWithLabels(0, """
        iget-object v0, p0, $outer
        iget-object v1, v0, $field
        invoke-static {v0, v1, p0, p1}, $LIST->chooseEmpty($OBJ$OBJ$LISTENER$VIEW)Z
        move-result v0
        if-eqz v0, :original
        return-void
    """, ExternalLabel("original", button.instructions.first()))
    val resume = screen.methods.single { it.name == "onResume" && it.parameterTypes.isEmpty() }
    val load = resume.calls(SCREEN, "loadData")
    check(load >= 0)
    resume.addInstructions(load, """
        iget-object v0, p0, $field
        invoke-static {v0}, $LIST->beforeLoad($OBJ)V
    """)
}

@Suppress("unused")
val localSmartPlaylistsPatch = bytecodePatch(
    name = "Local smart playlists",
    description = "Builds local smart playlists from grouped playlist and song rules, with optional limits, sorting, and live updates.",
    default = false,
) {
    dependsOn(appleMusicLibraryBindings, libraryPlaybackStrings, settingsStrings("smartplaylists", "strings"))
    compatibleWith(appleMusicCompatibility)

    execute {
        hookPlaylistList()
        // Bind to the same view model and arguments that the stock playlist fragment observes.
        val fragment = mutableClassDefBy("${COLLECTION}fragment/PlaylistFragment;")
        val bind = fragment.methods.single { it.parameterTypes == listOf("Z") && it.calls(MODEL, "withArguments") >= 0 }
        val index = bind.calls(MODEL, "withArguments")
        val args = bind.instructions[index] as FiveRegisterInstruction
        check(args.registerCount == 2 && bind.implementation!!.registerCount <= 16)
        bind.addInstruction(index + 1,
            "invoke-static {p0, v${args.registerC}, v${args.registerD}}, $BRIDGE->bind($OBJ$OBJ$BUNDLE)V")

        val model = mutableClassDefBy(MODEL)
        check(model.methods.any { it.name == "submitPlaylistResponse" && it.parameterTypes == listOf(
            "Lcom/apple/android/music/mediaapi/repository/MediaApiResponse;",
            "Lcom/apple/android/music/mediaapi/repository/cmd/MediaApiQueryCmd;",
        ) })
        model.methods.single { it.name == "getPlaylistData" && it.parameterTypes == List(4) { "Z" } }
            .intercept(0, "load($OBJ)Z")
        model.methods.single { it.name == "onCleared" && it.parameterTypes.isEmpty() }
            .addInstruction(0, "invoke-static/range {p0 .. p0}, $BRIDGE->clear($OBJ)V")

        // Reuse Apple's hidden download/add button state for playlists that only exist in memory.
        val action = model.methods.single { it.name == "getActionButtonState" && it.parameterTypes == listOf(ENTITY) }
        check(action.calls(MODEL, "isShowOfflineContentOnly") == 0)
        val offline = action.instructions[1] as OneRegisterInstruction
        action.addInstructionsWithLabels(2, """
            if-nez v${offline.registerA}, :original
            invoke-static/range {p0 .. p0}, $BRIDGE->local($OBJ)Z
            move-result v${offline.registerA}
        """, ExternalLabel("original", action.instructions[2]))

        val page = mutableClassDefBy(CONTROLLER)
        for (getter in listOf("isInSearchMode", "getHasNoSearchResults")) {
            check(page.methods.any { it.name == getter && it.parameterTypes.isEmpty() && it.returnType == "Z" })
        }
        check(model.methods.any { it.name == "getSearchResultItems" && it.parameterTypes.isEmpty() &&
            it.returnType == "Ljava/util/List;" })
        page.methods.single { it.name.startsWith("createPlaybackButtonClickListener$") &&
            it.parameterTypes == listOf(CONTROLLER, "Z", VIEW) }
            .intercept(2, "play(${OBJ}Z$VIEW)Z")
        page.methods.single { it.name.startsWith("addTrackModel$") &&
            it.parameterTypes.take(2) == listOf(CONTROLLER, ENTITY) && it.calls(CONTROLLER, "getPlaylistItemIndex") >= 0 &&
            it.returnType == "V" && it.instructions.any { instruction ->
                ((instruction as? ReferenceInstruction)?.reference as? MethodReference)?.name == "getSearchResultItems"
            } }
            .intercept(1, "select($OBJ$OBJ)Z")
        // A local rule has no cloud playlist to edit, download or share.
        for (name in listOf("onOptionSelectedToolbar", "handlePlaylistActionButtonClick")) {
            page.methods.single { it.name == name }.intercept(0, "manage($OBJ)Z")
        }
    }
}
