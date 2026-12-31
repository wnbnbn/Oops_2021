package android.os
class Looper private constructor() {
    companion object {
        private val main=Looper()
        fun getMainLooper()=main
        fun myLooper()=main
    }
}
class Handler(looper:Looper) {
    fun post(callback:Runnable):Boolean { callback.run(); return true }
}
