package runner

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files

/** Minimal JUnit-style runner: runs every @Test method of the named classes, injecting @TempDir fields. */
fun main(args: Array<String>) {
    var passed = 0
    val failures = ArrayList<String>()
    for (className in args) {
        val cls = Class.forName(className)
        val tempFields: List<Field> = cls.declaredFields.filter { it.isAnnotationPresent(TempDir::class.java) }
        for (method in cls.declaredMethods.sortedBy { it.name }) {
            if (!method.isAnnotationPresent(Test::class.java)) continue
            method.isAccessible = true
            try {
                val instance = cls.getDeclaredConstructor().newInstance()
                val created = ArrayList<File>()
                for (f in tempFields) {
                    f.isAccessible = true
                    val dir = Files.createTempDirectory("junit-temp").toFile()
                    created.add(dir)
                    when (f.type) {
                        File::class.java -> f.set(instance, dir)
                        java.nio.file.Path::class.java -> f.set(instance, dir.toPath())
                        else -> throw IllegalStateException("Unsupported @TempDir type: ${f.type}")
                    }
                }
                try {
                    method.invoke(instance)
                    passed++
                    println("PASS ${cls.simpleName}.${method.name}")
                } finally {
                    created.forEach { it.deleteRecursively() }
                }
            } catch (e: InvocationTargetException) {
                val cause = e.targetException ?: e
                failures.add("${cls.simpleName}.${method.name}: ${cause.javaClass.simpleName}: ${cause.message}")
                println("FAIL ${cls.simpleName}.${method.name}: ${cause.message}")
            }
        }
    }
    println("----")
    println("ran: ${passed + failures.size}, passed: $passed, failed: ${failures.size}")
    if (failures.isNotEmpty()) kotlin.system.exitProcess(1)
}
