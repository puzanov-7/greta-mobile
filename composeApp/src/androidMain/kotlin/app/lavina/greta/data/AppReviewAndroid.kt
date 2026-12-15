package app.lavina.greta.data

import android.app.Activity
import android.util.Log
import com.google.android.play.core.review.ReviewManagerFactory

/** Android: Google Play In-App Review API. */
actual object AppReview {
    actual fun requestReview(activity: Any?) {
        val act = activity as? Activity ?: run {
            Log.w("GRETA-Review", "activity = null, пропускаем")
            return
        }
        try {
            val manager = ReviewManagerFactory.create(act)
            val request = manager.requestReviewFlow()
            request.addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    val flow = task.result
                    manager.launchReviewFlow(act, flow)
                        .addOnCompleteListener { flowTask ->
                            if (flowTask.isSuccessful) {
                                Log.i("GRETA-Review", "review flow launched")
                            } else {
                                Log.w("GRETA-Review", "review flow failed")
                            }
                        }
                } else {
                    Log.w("GRETA-Review", "requestReviewFlow failed: ${task.exception}")
                }
            }
        } catch (e: Throwable) {
            // В play-версии без Play Services — молча
            Log.d("GRETA-Review", "In-App Review недоступен: ${e.message}")
        }
    }
}
