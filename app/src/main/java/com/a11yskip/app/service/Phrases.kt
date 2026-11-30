package com.a11yskip.app.service

/**
 * Everything the assistant says, in one place.
 *
 * Two moments only: when an ad is found, and when the job is finished. Narration in
 * between is noise — a user listening for the outcome does not need to hear "retrying",
 * and a voice that keeps talking over the ad's own audio is worse than silence.
 *
 * Rules for the wording: one sentence, ends with a full stop, same shape every time, and
 * never promises something the app cannot verify.
 */
object Phrases {

    /**
     * The one sentence heard when an ad is found.
     *
     * It names the action, not the coordinates: the reliable way out is the hardware key,
     * and a blind user cannot act on "the button is in the top right" anyway.
     */
    const val DISCOVERY = "发现广告，按音量加键尝试跳过。"

    /** Result: the ad is gone. */
    const val DONE = "已跳过。"

    /** Result: we could not close it, and we are not going to keep poking the screen. */
    const val FAILED = "没能关闭，建议返回上一页。"

    /** Result: the user declined. */
    const val CANCELLED = "已取消。"
}
