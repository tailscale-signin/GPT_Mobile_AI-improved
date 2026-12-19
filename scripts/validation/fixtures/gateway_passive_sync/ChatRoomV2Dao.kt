package dev.chungjungsoo.gptmobile.data.database.dao

import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2

class ChatRoomV2Dao {
    @Volatile var rooms = listOf(ChatRoomV2())
    suspend fun getChatRooms() = rooms
    suspend fun getChatRoom(id: Int) = rooms.singleOrNull { it.id == id }
}
