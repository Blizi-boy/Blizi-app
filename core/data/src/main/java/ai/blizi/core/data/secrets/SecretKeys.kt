package ai.blizi.core.data.secrets

/** Keys under which Blizi stores secrets. Values are encrypted at rest. */
object SecretKeys {
    const val NVIDIA_API_KEY = "nvidia_api_key"
    const val FISH_AUDIO_API_KEY = "fish_audio_api_key"
    const val FISH_AUDIO_VOICE_ID = "fish_audio_voice_id"
}
