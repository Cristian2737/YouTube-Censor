/* GPL-3.0-or-later: experimental caption-based profanity filter. */
package app.morphe.patches.youtube.video.profanity

import app.morphe.patcher.patch.patch
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patches.youtube.video.volume.AudioSinkSetVolumeFingerprint
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import app.morphe.patches.shared.misc.settings.preference.PreferenceScreenPreference
import app.morphe.patches.shared.misc.settings.preference.ListPreference
import app.morphe.patches.shared.misc.settings.preference.SwitchPreference
import app.morphe.patches.shared.misc.settings.preference.TextPreference
import app.morphe.patches.youtube.layout.captions.translatedCaptionPensPatch
import app.morphe.patches.youtube.misc.settings.PreferenceScreen
import app.morphe.patches.youtube.misc.settings.settingsPatch
import app.morphe.patches.youtube.misc.navigation.addBrowseIdHook
import app.morphe.patches.youtube.misc.navigation.addSearchResultsHook
import app.morphe.patches.youtube.misc.navigation.browseIdHookPatch
import app.morphe.patches.youtube.misc.toolbar.hookToolBar
import app.morphe.patches.youtube.misc.toolbar.toolBarHookPatch
import app.morphe.patches.youtube.shared.Constants.COMPATIBILITY_YOUTUBE
import app.morphe.patches.youtube.video.information.videoInformationPatch
import app.morphe.patches.youtube.video.information.videoTimeHook
import app.morphe.patches.youtube.video.videoid.hookVideoId
import app.morphe.patches.youtube.video.volume.playerVolumeHookPatch
import app.morphe.util.ResourceGroup
import app.morphe.util.copyResources

private const val EXTENSION_CLASS =
    "Lapp/morphe/extension/youtube/patches/ProfanityFilterPatch;"
private const val CHANNEL_CLASS =
    "Lapp/morphe/extension/youtube/patches/ProfanityChannelWhitelist;"

@Suppress("unused")
val profanityFilterPatch = patch(
    name = "YouTube Censor",
    description = "Mutes caption-timed profanity and optionally masks subtitle text locally. Requires a caption track.",
) {
    dependsOn(
        translatedCaptionPensPatch,
        videoInformationPatch,
        playerVolumeHookPatch,
        settingsPatch,
        toolBarHookPatch,
        browseIdHookPatch,
    )
    compatibleWith(COMPATIBILITY_YOUTUBE)
    execute {
        // Only the media sink linked to Morphe's existing volume hook. Keep
        // the volume scheduler on builds without this exact input/output pair.
        val sink = AudioSinkSetVolumeFingerprint.classDef.methods
        val input = sink.singleOrNull {
            it.returnType == "Z" && it.parameterTypes.map { t -> t.toString() } ==
                listOf("Ljava/nio/ByteBuffer;", "J", "I") && it.implementation != null &&
                (it.accessFlags and 8) == 0
        }
        val writes = sink.flatMap { method ->
            method.implementation?.instructions?.mapIndexedNotNull { index, insn ->
                if (insn.opcode == Opcode.INVOKE_VIRTUAL && insn is FiveRegisterInstruction &&
                    (insn as? ReferenceInstruction)?.reference.toString() ==
                    "Landroid/media/AudioTrack;->write(Ljava/nio/ByteBuffer;II)I")
                    Triple(method, index, insn) else null
            } ?: emptyList()
        }
        if (input != null && input.implementation!!.registerCount > 5 && writes.size == 1) {
            val (output, index, call) = writes.single()
            val pcm = "Lapp/morphe/extension/youtube/patches/ProfanityAudio;"
            output.replaceInstruction(index, "invoke-static { v${call.registerC}, v${call.registerD}, v${call.registerE}, v${call.registerF} }, $pcm->write(Landroid/media/AudioTrack;Ljava/nio/ByteBuffer;II)I")
            // Return false before the sink queues an unfiltered first
            // packet. The renderer retains it for the next nonblocking call.
            input.addInstructions(0, """
                invoke-static/range { p1 .. p3 }, $pcm->accept(Ljava/nio/ByteBuffer;J)Z
                move-result v0
                if-nez v0, :ytc_ready
                return v0
                :ytc_ready
                nop
            """)
        }
        copyResources("profanity", ResourceGroup("drawable",
            "morphe_censor_channel_add.xml", "morphe_censor_channel_allowed.xml"))
        PreferenceScreen.PLAYER.addPreferences(
            PreferenceScreenPreference(
                key = "morphe_profanity_screen",
                sorting = PreferenceScreenPreference.Sorting.UNSORTED,
                preferences = setOf(
                    SwitchPreference("morphe_profanity_filter", summary = true),
                    SwitchPreference("morphe_profanity_censor_captions", summary = true),
                    TextPreference("morphe_profanity_words_editor",
                        tag = "app.morphe.extension.youtube.patches.ProfanityWordsPreference"),
                    TextPreference("morphe_profanity_channels_editor",
                        tag = "app.morphe.extension.youtube.patches.ProfanityChannelsPreference"),
                    PreferenceScreenPreference(
                        key = "morphe_profanity_timing",
                        sorting = PreferenceScreenPreference.Sorting.UNSORTED,
                        preferences = setOf(
                            SwitchPreference("morphe_profanity_web_timing", summary = true),
                            SwitchPreference("morphe_profanity_short_estimates", summary = true),
                            TextPreference("morphe_profanity_mute_buffer"),
                            TextPreference("morphe_profanity_mute_duration"),
                        ),
                    ),
                    PreferenceScreenPreference(
                        key = "morphe_profanity_advanced",
                        sorting = PreferenceScreenPreference.Sorting.UNSORTED,
                        preferences = setOf(
                            TextPreference("morphe_profanity_custom_regex"),
                            SwitchPreference("morphe_profanity_word_boundary", summary = true),
                            ListPreference("morphe_profanity_censor_style"),
                            SwitchPreference("morphe_profanity_diagnostics", summary = true),
                            SwitchPreference("morphe_profanity_test_audio", summary = true),
                        ),
                    ),
                ),
            ),
        )
        hookVideoId("$EXTENSION_CLASS->onVideoId(Ljava/lang/String;)V")
        videoTimeHook(EXTENSION_CLASS, "videoTimeChanged")
        hookToolBar("$CHANNEL_CLASS->setSearchButtonView")
        addBrowseIdHook("$CHANNEL_CLASS->setBrowseId(Ljava/lang/String;)V")
        addSearchResultsHook("$CHANNEL_CLASS->clearBrowseId()V")
    }
}
