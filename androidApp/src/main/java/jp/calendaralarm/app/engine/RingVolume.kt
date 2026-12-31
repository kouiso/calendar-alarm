package jp.calendaralarm.app.engine

/** 鳴り始めの音量の決め方 (#148) */
internal data class RingVolumePlan(
    /** 鳴り始めに MediaPlayer.setVolume へ渡す値。null は呼ばない (端末のアラーム音量のまま) */
    val start: Float?,
    /** 30 秒かけて上げる先。null は上げない */
    val rampTo: Float?,
)

internal object RingVolume {
    const val CRESCENDO_START = 0.05f

    /** @param volumePercent アプリの音量。0 以下は端末のアラーム音量に従う */
    fun plan(volumePercent: Int, crescendo: Boolean): RingVolumePlan {
        // WHY: MediaPlayer の 1.0 は端末のアラーム音量そのもの。端末に従う時も、端末の音量に触れずにここまで上げられる
        val target = if (volumePercent > 0) volumePercent.coerceAtMost(100) / 100f else 1f
        return when {
            // WHY: 目標が鳴り始めの音量以下だと、「上げる」のに小さくなっていく
            crescendo && target > CRESCENDO_START -> RingVolumePlan(CRESCENDO_START, target)
            volumePercent > 0 -> RingVolumePlan(target, null)
            else -> RingVolumePlan(null, null)
        }
    }
}
