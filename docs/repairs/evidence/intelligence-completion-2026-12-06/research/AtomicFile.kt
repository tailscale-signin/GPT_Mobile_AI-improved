package android.util
class AtomicFile(file:java.io.File) {
 fun openRead():java.io.FileInputStream=error("Unexercised Android AtomicFile boundary")
 fun startWrite():java.io.FileOutputStream=error("Unexercised Android AtomicFile boundary")
 fun finishWrite(output:java.io.FileOutputStream):Unit=error("Unexercised Android AtomicFile boundary")
 fun failWrite(output:java.io.FileOutputStream):Unit=error("Unexercised Android AtomicFile boundary")
 fun delete():Unit=error("Unexercised Android AtomicFile boundary")
}
