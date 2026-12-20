package dev.chungjungsoo.gptmobile.data.privacy

import dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2

/** A usage receipt does not change the saved policy, but still excludes a chat from diagnostics. */
internal fun ChatRoomV2?.allowsRequestHistory(): Boolean =
    this != null && id > 0 && !isTemporary && !privacyModeLocked && !privacyModeEnabled

/** Copy only identity and policy. Never retain a draft or a title in a queued request guard. */
internal data class ConversationDispatchPolicy(
    val chatId: Int,
    val createdAt: Long,
    val locked: Boolean,
    val temporary: Boolean
) {
    constructor(room: ChatRoomV2) : this(room.id, room.createdAt, room.privacyModeLocked, room.isTemporary)

    fun accepts(room: ChatRoomV2?): Boolean =
        room != null &&
            chatId > 0 &&
            room.id == chatId &&
            room.createdAt == createdAt &&
            room.privacyModeLocked == locked &&
            room.isTemporary == temporary

    fun guard(parent: RequestAuthorizationGuard?, load: suspend (Int) -> ChatRoomV2?): RequestAuthorizationGuard =
        RequestAuthorizationGuard(parent?.revision.orEmpty(), parent?.authority) {
            parent?.validate?.invoke()
            if (!accepts(load(chatId))) throw DispatchPolicyChangedException(listOf("conversationPrivacy"))
        }
}
