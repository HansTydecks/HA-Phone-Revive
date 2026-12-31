package de.phonerevive.core.esphome

/** Nachrichten-IDs aus api.proto (esphome/aioesphomeapi). */
object Msg {
    const val HELLO_REQUEST = 1
    const val HELLO_RESPONSE = 2
    const val AUTH_REQUEST = 3
    const val AUTH_RESPONSE = 4
    const val DISCONNECT_REQUEST = 5
    const val DISCONNECT_RESPONSE = 6
    const val PING_REQUEST = 7
    const val PING_RESPONSE = 8
    const val DEVICE_INFO_REQUEST = 9
    const val DEVICE_INFO_RESPONSE = 10
    const val LIST_ENTITIES_REQUEST = 11
    const val LIST_BINARY_SENSOR = 12
    const val LIST_LIGHT = 15
    const val LIST_SENSOR = 16
    const val LIST_SWITCH = 17
    const val LIST_TEXT_SENSOR = 18
    const val LIST_DONE = 19
    const val SUBSCRIBE_STATES = 20
    const val BINARY_SENSOR_STATE = 21
    const val LIGHT_STATE = 24
    const val SENSOR_STATE = 25
    const val SWITCH_STATE = 26
    const val TEXT_SENSOR_STATE = 27
    const val SUBSCRIBE_LOGS = 28
    const val LOG_RESPONSE = 29
    const val LIGHT_COMMAND = 32
    const val SWITCH_COMMAND = 33
    const val SUBSCRIBE_HA_SERVICES = 34
    const val HA_ACTION_REQUEST = 35
    const val GET_TIME_REQUEST = 36
    const val GET_TIME_RESPONSE = 37
    const val SUBSCRIBE_HA_STATES = 38
    const val SUBSCRIBE_HA_STATE_RESPONSE = 39
    const val HA_STATE_RESPONSE = 40
    const val LIST_SERVICES = 41
    const val EXECUTE_SERVICE = 42
    const val LIST_CAMERA = 43
    const val CAMERA_IMAGE_RESPONSE = 44
    const val CAMERA_IMAGE_REQUEST = 45
    const val LIST_NUMBER = 49
    const val NUMBER_STATE = 50
    const val NUMBER_COMMAND = 51
    const val LIST_SELECT = 52
    const val SELECT_STATE = 53
    const val SELECT_COMMAND = 54
    const val LIST_BUTTON = 61
    const val BUTTON_COMMAND = 62
    const val LIST_MEDIA_PLAYER = 63
    const val MEDIA_PLAYER_STATE = 64
    const val MEDIA_PLAYER_COMMAND = 65
    const val SUBSCRIBE_BLE_ADVERTISEMENTS = 66
    const val SUBSCRIBE_BLE_CONNECTIONS_FREE = 80
    const val BLE_CONNECTIONS_FREE = 81
    const val UNSUBSCRIBE_BLE_ADVERTISEMENTS = 87
    const val SUBSCRIBE_VOICE_ASSISTANT = 89
    const val VOICE_ASSISTANT_REQUEST = 90
    const val VOICE_ASSISTANT_RESPONSE = 91
    const val VOICE_ASSISTANT_EVENT = 92
    const val BLE_RAW_ADVERTISEMENTS = 93
    const val LIST_TEXT = 97
    const val TEXT_STATE = 98
    const val TEXT_COMMAND = 99
    const val VOICE_ASSISTANT_AUDIO = 106
    const val LIST_EVENT = 107
    const val VOICE_ASSISTANT_TIMER_EVENT = 115
    const val EVENT_RESPONSE = 108
    const val VOICE_ASSISTANT_ANNOUNCE_REQUEST = 119
    const val VOICE_ASSISTANT_ANNOUNCE_FINISHED = 120
    const val VOICE_ASSISTANT_CONFIGURATION_REQUEST = 121
    const val VOICE_ASSISTANT_CONFIGURATION_RESPONSE = 122
    const val VOICE_ASSISTANT_SET_CONFIGURATION = 123
    const val BLE_SCANNER_STATE = 126
    const val BLE_SCANNER_SET_MODE = 127
}

/** Feature-Flags (aioesphomeapi.model). */
object Features {
    const val BLE_PASSIVE_SCAN = 1
    const val BLE_RAW_ADVERTISEMENTS = 1 shl 5
    const val BLE_STATE_AND_MODE = 1 shl 6

    const val VOICE_ASSISTANT = 1
    const val VOICE_SPEAKER = 1 shl 1
    const val VOICE_API_AUDIO = 1 shl 2
    const val VOICE_TIMERS = 1 shl 3
    const val VOICE_ANNOUNCE = 1 shl 4
    const val VOICE_START_CONVERSATION = 1 shl 5

    const val MP_PAUSE = 1
    const val MP_VOLUME_SET = 1 shl 2
    const val MP_VOLUME_MUTE = 1 shl 3
    const val MP_TURN_ON = 1 shl 7
    const val MP_TURN_OFF = 1 shl 8
    const val MP_PLAY_MEDIA = 1 shl 9
    const val MP_STOP = 1 shl 12
}

/** Ereignistypen des Sprach-Pipelines (VoiceAssistantEvent). */
object VoiceEvent {
    const val ERROR = 0
    const val RUN_START = 1
    const val RUN_END = 2
    const val STT_START = 3
    const val STT_END = 4
    const val INTENT_START = 5
    const val INTENT_END = 6
    const val TTS_START = 7
    const val TTS_END = 8
    const val WAKE_WORD_START = 9
    const val WAKE_WORD_END = 10
    const val STT_VAD_START = 11
    const val STT_VAD_END = 12
}
