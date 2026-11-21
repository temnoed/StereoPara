package com.stereopara.model

enum class Role { MASTER, SLAVE, NONE }

enum class Channel { LEFT, RIGHT }

data class SlaveInfo(
    val ip: String,
    val channel: Channel = Channel.RIGHT,
    val lastSeenMs: Long = System.currentTimeMillis()
)
