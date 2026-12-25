package android.content

import android.net.ConnectivityManager

/** Host port only: Android service lookup is not qualified by this harness. */
open class Context(var connectivity: ConnectivityManager? = ConnectivityManager()) {
    var serviceFailure: Exception? = null
    open fun getSystemService(name: String): Any? {
        serviceFailure?.let { throw it }
        return connectivity
    }
    companion object {
        const val CONNECTIVITY_SERVICE = "connectivity"
    }
}
