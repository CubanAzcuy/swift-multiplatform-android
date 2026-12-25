/*
 * Copyright 2026 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */
package dev.swiftmultiplatform.interop

import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The Java half of Swift's JavaObject: classes, methods and listeners by name. Only for the main thread. */
object JavaCalls {
    /** The number in the last answer, as bits. */
    @JvmStatic val out: ByteBuffer = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val methods = HashMap<Triple<Class<*>, String, Int>, List<Method>>()

    // The kinds of values, as in Swift: 0 null, 1 Boolean, 2 Int, 3 Long, 4 Float, 5 Double, 6 String, 7 any other object.
    @JvmStatic fun box(kind: Int, bits: Long): Any = when (kind) { 1 -> bits != 0L; 2 -> bits.toInt(); 3 -> bits; 4 -> Float.fromBits(bits.toInt()); else -> Double.fromBits(bits) }
    @JvmStatic fun kind(o: Any?): Int {
        fun put(kind: Int, bits: Long): Int { out.putLong(0, bits); return kind }
        return when (o) {
            null, Unit -> 0
            is Boolean -> put(1, if (o) 1 else 0)
            is Int, is Short, is Byte -> put(2, (o as Number).toLong()); is Char -> put(2, o.code.toLong())
            is Long -> put(3, o); is Float -> put(4, o.toRawBits().toLong()); is Double -> put(5, o.toRawBits())
            is String -> 6
            else -> 7
        }
    }
    private fun find(name: String): Class<*> = Class.forName(name, true, Thread.currentThread().contextClassLoader ?: JavaCalls::class.java.classLoader)

    @JvmStatic fun create(cls: String, args: Array<Any?>): Any? = told("new $cls") {
        val c = find(cls).constructors.filter { it.parameterCount == args.size }.mapNotNull { m -> fit(m.parameterTypes, args)?.let { m to it } }.minByOrNull { it.second.first }
            ?: throw NoSuchMethodException("no constructor of $cls takes ${types(args)}")
        c.first.newInstance(*c.second.second)
    }
    /** [target] is an object, or null for a static method of [cls]. */
    @JvmStatic fun call(target: Any?, cls: String?, name: String, args: Array<Any?>): Any? = told(name) {
        val c = target?.javaClass ?: find(cls!!)
        val m = named(c, name, args.size).mapNotNull { m -> fit(m.parameterTypes, args)?.let { m to it } }.minByOrNull { it.second.first }
            ?: throw NoSuchMethodException("${c.name}.$name does not take ${types(args)}")
        m.first.invoke(target, *m.second.second)
    }
    /** Reads a field, a constant for example, or sets it when [set]. */
    @JvmStatic fun field(target: Any?, cls: String?, name: String, set: Boolean, value: Any?): Any? = told(name) {
        val f = (target?.javaClass ?: find(cls!!)).getField(name)
        if (set) { f.set(target, fit(arrayOf(f.type), arrayOf(value))!!.second[0]); null } else f.get(target)
    }
    /** An object with [interfaces], whose methods Swift runs. */
    @JvmStatic fun listener(interfaces: String, id: Long): Any? = told(interfaces) {
        val all = interfaces.split(",").map { find(it) }.toTypedArray()
        Proxy.newProxyInstance(all[0].classLoader ?: JavaCalls::class.java.classLoader, all, Listener(id))
    }
    private class Listener(val id: Long) : InvocationHandler {
        override fun invoke(proxy: Any, m: Method, args: Array<Any?>?): Any? = when {
            m.declaringClass == Any::class.java -> when (m.name) { "equals" -> proxy === args!![0]; "hashCode" -> System.identityHashCode(proxy); else -> "Swift listener $id" }
            android.os.Looper.myLooper() != android.os.Looper.getMainLooper() -> { main.post { called(id, m.name, args ?: arrayOf()) }; none(m.returnType) }
            else -> called(id, m.name, args ?: arrayOf())?.let { convert(m.returnType, it) } ?: none(m.returnType)
        }
        protected fun finalize() { main.post { forgotten(id) } }
    }
    private fun none(t: Class<*>): Any? = when (t) { Boolean::class.java -> false; Void.TYPE -> null; else -> if (t.isPrimitive) convert(t, 0) else null }
    @JvmStatic external fun called(id: Long, method: String, args: Array<Any?>): Any?
    /** Nothing in Java holds the listener any more. */
    @JvmStatic external fun forgotten(id: Long)

    /** Methods declared where they may be called: a hidden class's method is found in the public class or interface it comes from. */
    private fun named(c: Class<*>, name: String, count: Int) = methods.getOrPut(Triple(c, name, count)) {
        val seen = LinkedHashSet<Class<*>>()
        fun add(k: Class<*>?) { if (k == null || !seen.add(k)) return; add(k.superclass); k.interfaces.forEach(::add) }
        add(c)
        seen.filter { Modifier.isPublic(it.modifiers) }.flatMap { k -> k.methods.filter { it.name == name && it.parameterCount == count && Modifier.isPublic(it.declaringClass.modifiers) } }.distinct()
    }
    /** The arguments as the parameters want them and how far off they were, or null when they don't fit. */
    private fun fit(params: Array<Class<*>>, args: Array<Any?>): Pair<Int, Array<Any?>>? {
        var off = 0
        val r = arrayOfNulls<Any?>(args.size)
        for (i in args.indices) {
            val p = params[i]; val a = args[i]
            if (a == null) { if (p.isPrimitive) return null; continue }
            r[i] = convert(p, a) ?: return null
            off += when { p.kotlin.javaObjectType == a.javaClass || p == a.javaClass -> 0; p == Any::class.java -> 20; a is Number -> distance(p); else -> 1 }
        }
        return off to r
    }
    private fun distance(p: Class<*>) = when (p) { Int::class.java -> 1; Long::class.java -> 2; Float::class.java -> 3; Double::class.java -> 4; else -> 6 }
    private fun convert(p: Class<*>, a: Any): Any? = when {
        p.isInstance(a) -> a
        a is Boolean -> if (p == Boolean::class.java) a else null
        a is Number -> when (p.kotlin.javaPrimitiveType ?: p) {          // a boxed parameter takes what its primitive does
            Int::class.java -> if (a is Float || a is Double) null else a.toInt()
            Long::class.java -> if (a is Float || a is Double) null else a.toLong()
            Float::class.java -> a.toFloat(); Double::class.java -> a.toDouble()
            Short::class.java -> a.toShort(); Byte::class.java -> a.toByte(); Char::class.java -> a.toInt().toChar()
            else -> null
        }
        else -> null
    }
    private fun types(a: Array<Any?>) = a.joinToString(", ", "(", ")") { it?.javaClass?.name ?: "null" }
    /** What goes wrong is told in the log, and the answer is null. */
    private inline fun told(what: String, body: () -> Any?): Any? = try { body() } catch (e: Throwable) {
        android.util.Log.e("Compose", "Swift called $what", if (e is InvocationTargetException) e.targetException else e); null
    }
}
