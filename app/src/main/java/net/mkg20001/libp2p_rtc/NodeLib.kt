package net.mkg20001.libp2p_rtc

import android.content.Context

/**
 * rtc-node as a library (libp2p-rtc src/bin/rtc-node/jni.rs, shipped as librtc_node.so). Its JNI exports are named for
 * this class, so it lives in libp2p-rtc's package. Flags come from RTC_NODE_ARGS, the log goes to RTC_NODE_LOG.
 */
object NodeLib {
    /** Blocks until [stop] or an error; once per process. */
    @JvmStatic external fun run(context: Context): Int
    @JvmStatic external fun stop()
}
