package io.keepalive.android.testing

import android.content.BroadcastReceiver

// a receiver reads its `resultCode` from the PendingResult that the framework gives it.
//  neither its constructor nor setPendingResult() is in the SDK stub, so reflect

fun pendingResultWithCode(code: Int): BroadcastReceiver.PendingResult {
    // Constructor signature (stable across recent SDKs):
    //   PendingResult(int resultCode, String resultData, Bundle resultExtras,
    //                 int type, boolean ordered, boolean sticky,
    //                 IBinder token, int userId, int flags)
    val ctor = BroadcastReceiver.PendingResult::class.java.declaredConstructors
        .maxByOrNull { it.parameterCount }!!
    ctor.isAccessible = true
    val args: Array<Any?> = ctor.parameterTypes.mapIndexed { i, type ->
        when {
            i == 0 -> code  // resultCode
            type == Int::class.javaPrimitiveType -> 0
            type == Boolean::class.javaPrimitiveType -> false
            else -> null
        }
    }.toTypedArray()
    return ctor.newInstance(*args) as BroadcastReceiver.PendingResult
}

fun BroadcastReceiver.installPendingResult(pendingResult: BroadcastReceiver.PendingResult) {
    BroadcastReceiver::class.java
        .getMethod("setPendingResult", BroadcastReceiver.PendingResult::class.java)
        .invoke(this, pendingResult)
}
