package com.hyperboom.capture.root

/** Only identities verified from the installed 8.0.78/3180 ChatFooter + voice touch listener.
 * Other versions use generic semantics; never assume obfuscated resource names are stable. */
internal object WeChatVoiceResource {
    const val VERIFIED_VERSION_CODE = 3180L
    const val VOICE_BUTTON = "com.tencent.mm:id/p6x"
    fun verifiedIds(packageName: String, versionCode: Long): Set<String> =
        if (packageName == HoldControlPolicy.WECHAT && versionCode == VERIFIED_VERSION_CODE) setOf(VOICE_BUTTON)
        else emptySet()
}
