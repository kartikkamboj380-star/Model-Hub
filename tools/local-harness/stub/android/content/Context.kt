package android.content

import java.io.File

/**
 * Minimal android.content.Context stub for the local harness: just enough
 * for store classes that only touch app-private files. NOT a real Android.
 */
abstract class Context {
    open fun getFilesDir(): File = throw UnsupportedOperationException("stub")
    open fun getApplicationContext(): Context = this
    open fun getPackageName(): String = "stub"
}
