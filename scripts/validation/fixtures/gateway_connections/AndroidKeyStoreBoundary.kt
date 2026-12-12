package android.security.keystore

/** Compile-only Android boundary. Tests inject a real JVM ECDSA signer; this path must never execute. */
class KeyGenParameterSpec : java.security.spec.AlgorithmParameterSpec {
    class Builder(alias: String, purposes: Int) {
        init {
            error("Android Keystore is not qualified by this host run: $alias/$purposes")
        }
        fun setAlgorithmParameterSpec(value: java.security.spec.AlgorithmParameterSpec): Builder = error("Android boundary: $value")
        fun setDigests(vararg values: String): Builder = error("Android boundary: ${values.size}")
        fun build(): KeyGenParameterSpec = error("Android boundary")
    }
}

object KeyProperties {
    const val KEY_ALGORITHM_EC = "EC"
    const val PURPOSE_SIGN = 4
    const val PURPOSE_VERIFY = 8
    const val DIGEST_SHA256 = "SHA-256"
}
