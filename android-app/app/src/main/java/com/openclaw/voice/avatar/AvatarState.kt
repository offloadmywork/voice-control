package com.openclaw.voice.avatar

enum class AvatarState {
    IDLE,
    LISTENING,
    PROCESSING,
    SPEAKING,
    ERROR,
    FLAIR
}

enum class AvatarMotionState {
    IDLE_DOCKED,
    IDLE_DRIFT,
    PRESSING
}
