package app.lavina.greta.data

import android.app.Activity
import java.lang.ref.WeakReference

/** Android: слабая ссылка на текущую Activity (ставится в MainActivity). */
private var currentActivityRef: WeakReference<Activity>? = null

fun setCurrentActivity(activity: Activity?) {
    currentActivityRef = if (activity != null) WeakReference(activity) else null
}

actual fun getCurrentActivity(): Any? = currentActivityRef?.get()
