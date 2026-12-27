package io.github.cfraz89.slipstream.hidden

import android.os.IBinder
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Proxy
import java.lang.reflect.Type
import java.util.concurrent.ConcurrentHashMap

/** A hidden member that's missing or refused, or a checked exception from one. */
class HiddenApiException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Hidden platform APIs behind Kotlin interfaces. A call goes to the target's public method of the
 * same name and matching parameters; without one, a property reads the field of its name. [Any]
 * parameters stand for hidden types, `Array<Any>` for arrays of them. A result declared as another such interface, or a List of
 * one, comes back wrapped, and wrapped arguments go through unwrapped.
 */
object Hidden {
    fun type(name: String): Class<*> = try {
        Class.forName(name)
    } catch (e: ClassNotFoundException) {
        throw HiddenApiException("No $name", e)
    }

    /** [target]'s members as [T]. */
    inline fun <reified T : Any> wrap(target: Any): T = adapt(T::class.java, target)

    /** [className]'s static members as [T]. */
    inline fun <reified T : Any> statics(className: String): T = proxy(T::class.java, null, type(className))

    /** A system service as its AIDL interface [aidl], unwrapped, e.g. to hand a constructor. */
    fun binder(name: String, aidl: String): Any {
        val binder = statics<ServiceManager>("android.os.ServiceManager").getService(name)
            ?: throw HiddenApiException("No $name service")
        return type("$aidl\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
    }

    /** As [binder], wrapped as [T]. */
    inline fun <reified T : Any> service(name: String, aidl: String): T = wrap(binder(name, aidl))

    /** Any constructor of [type] the arguments fit, private ones included. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> new(type: Class<T>, vararg args: Any?): T {
        val raw = args.map(::unwrap).toTypedArray()
        val constructor = type.declaredConstructors.firstOrNull { fits(it.parameterTypes, raw) } as Constructor<T>?
            ?: throw HiddenApiException("No ${type.name} constructor for ${raw.size} arguments")
        constructor.isAccessible = true
        return call { constructor.newInstance(*raw) }!!
    }

    /** As [new], for a hidden class, wrapped as [T]. */
    inline fun <reified T : Any> new(className: String, vararg args: Any?): T =
        adapt(T::class.java, new(type(className), *args))

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> adapt(api: Class<T>, value: Any): T =
        if (api.isInstance(value)) value as T else proxy(api, value, value.javaClass)

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> proxy(api: Class<T>, target: Any?, type: Class<*>): T =
        Proxy.newProxyInstance(api.classLoader, arrayOf(api), Handler(target, type)) as T

    private class Handler(val target: Any?, val type: Class<*>) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            if (method.declaringClass == Any::class.java) {
                return when (method.name) {
                    "equals" -> proxy === args?.get(0)
                    "hashCode" -> System.identityHashCode(proxy)
                    else -> "Hidden(${target ?: type.name})"
                }
            }
            val raw = args.orEmpty().map(::unwrap).toTypedArray()
            val result = when (val member = resolve(type, method, raw)) {
                is Method -> call { member.invoke(target, *raw) }
                is Field -> call { member.get(target) }
                else -> throw HiddenApiException("No ${type.name}.${method.name}")
            }
            return convert(result, method.genericReturnType)
        }
    }

    private val members = ConcurrentHashMap<Pair<Class<*>, Method>, Member>()

    /** Overloads matching alike are told apart by [args], and then not cached. */
    private fun resolve(type: Class<*>, method: Method, args: Array<Any?>): Member? = members[type to method] ?: run {
        val params = method.parameterTypes
        val candidates = type.methods.filter { it.name == method.name && matches(it.parameterTypes, params) }
        if (candidates.size > 1) return candidates.firstOrNull { fits(it.parameterTypes, args) } ?: candidates.first()
        val found = candidates.firstOrNull() ?: if (params.isEmpty()) field(type, method.name) else null
        found?.also { members[type to method] = it }
    }

    /** `getTaskId` reads `taskId`; `isVisible` reads `isVisible`. */
    private fun field(type: Class<*>, name: String): Field? {
        val property = if (name.startsWith("get") && name.length > 3) name[3].lowercase() + name.substring(4) else name
        return type.fields.firstOrNull { it.name == property || it.name == name }
    }

    private fun matches(hidden: Array<Class<*>>, declared: Array<Class<*>>) =
        hidden.size == declared.size && hidden.indices.all { i ->
            val d = declared[i]
            when {
                d == Any::class.java -> !hidden[i].isPrimitive
                d == Array<Any>::class.java -> hidden[i].isArray && !hidden[i].componentType!!.isPrimitive
                else -> hidden[i] == d || hidden[i].isAssignableFrom(d)
            }
        }

    private fun fits(params: Array<Class<*>>, args: Array<Any?>) =
        params.size == args.size && params.indices.all { i ->
            val arg = args[i]
            if (arg == null) !params[i].isPrimitive else box(params[i]).isInstance(arg)
        }

    private fun box(type: Class<*>): Class<*> = if (type.isPrimitive) type.kotlin.javaObjectType else type

    private fun unwrap(arg: Any?): Any? {
        if (arg == null || !Proxy.isProxyClass(arg.javaClass)) return arg
        return (Proxy.getInvocationHandler(arg) as? Handler)?.target ?: arg
    }

    private fun convert(value: Any?, type: Type): Any? {
        if (value == null) return null
        if (type is Class<*> && type.isInterface && !type.isInstance(value)) return proxy(type, value, value.javaClass)
        if (type is ParameterizedType && type.rawType == List::class.java && value is List<*>) {
            val element = type.actualTypeArguments.firstOrNull()
            if (element is Class<*> && element.isInterface) return value.map { convert(it, element) }
        }
        return value
    }

    private inline fun <T> call(block: () -> T): T = try {
        block()
    } catch (e: InvocationTargetException) {
        when (val cause = e.targetException) {
            is RuntimeException -> throw cause
            is Error -> throw cause
            else -> throw HiddenApiException(cause.toString(), cause)
        }
    } catch (e: ReflectiveOperationException) {
        throw HiddenApiException(e.toString(), e)
    }
}

interface ServiceManager {
    fun getService(name: String): IBinder?
}
