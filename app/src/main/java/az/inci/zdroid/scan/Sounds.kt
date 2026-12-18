package az.inci.zdroid.scan

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import az.inci.zdroid.R

/** Legacy's error sound (`serror3.ogg`), played when a scan-driven screen reports a failure. */
class Sounds(context: Context) {
    private val pool = SoundPool.Builder().setMaxStreams(1)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        .build()
    private val error = pool.load(context, R.raw.error_sound, 1)

    fun fail() {
        pool.play(error, 1f, 1f, 1, 0, 1f)
    }
}