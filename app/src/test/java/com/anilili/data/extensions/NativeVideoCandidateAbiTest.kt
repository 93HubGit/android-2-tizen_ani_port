package com.anilili.data.extensions

import android.app.Application
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks actual pinned DEX reference declarations against the bundled host, without running DEX. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeVideoCandidateAbiTest {
    @Test fun reviewedArteCandidateReferencesLinkToTheExistingHostApis() {
        val bytes = requireNotNull(javaClass.classLoader!!.getResourceAsStream("native-video-candidate-arte-46.json"))
            .use { it.readBytes() }
        val fixture = extensionJson(bytes, 64 * 1024)
        assertEquals("anilife.native-candidate-abi.v1", fixture.getValue("format").jsonPrimitive.content)
        assertEquals("9384f720f7ddf51f6c9dc3d2bc625f3e898988bcb0c1ff76af22061510f695aa",
            fixture.getValue("artifact").jsonObject.getValue("sha256").jsonPrimitive.content)
        val failures = mutableListOf<String>()
        fixture.getValue("methods").jsonArray.forEach { value ->
            val reference = value.jsonPrimitive.content
            val owner = reference.substringBefore("->")
            val signature = reference.substringAfter("->")
            try {
                val type = load(owner)
                val exists = if (signature.startsWith("<init>")) type.declaredConstructors.any {
                    "<init>" + parameters(it.parameterTypes) + "V" == signature
                } else hierarchy(type).any { candidate -> candidate.declaredMethods.any {
                    it.name + parameters(it.parameterTypes) + descriptor(it.returnType) == signature
                } }
                if (!exists) failures += reference
            } catch (failure: ReflectiveOperationException) { failures += "$reference (${failure.javaClass.simpleName})" }
            catch (failure: LinkageError) { failures += "$reference (${failure.javaClass.simpleName})" }
        }
        fixture.getValue("fields").jsonArray.forEach { value ->
            val reference = value.jsonPrimitive.content
            val owner = reference.substringBefore("->")
            val signature = reference.substringAfter("->")
            try {
                if (hierarchy(load(owner)).none { type -> type.declaredFields.any {
                    it.name + ":" + descriptor(it.type) == signature
                } }) failures += reference
            } catch (failure: ReflectiveOperationException) { failures += "$reference (${failure.javaClass.simpleName})" }
            catch (failure: LinkageError) { failures += "$reference (${failure.javaClass.simpleName})" }
        }
        assertTrue("Pinned candidate has unsupported host references:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    private fun load(descriptor: String): Class<*> {
        require(descriptor.startsWith('L') && descriptor.endsWith(';'))
        return Class.forName(descriptor.substring(1, descriptor.length - 1).replace('/', '.'), false, javaClass.classLoader)
    }
    private fun hierarchy(type: Class<*>): Sequence<Class<*>> = sequence {
        yield(type)
        type.superclass?.let { yieldAll(hierarchy(it)) }
        type.interfaces.forEach { yieldAll(hierarchy(it)) }
    }
    private fun parameters(types: Array<Class<*>>) = types.joinToString("", "(", ")", transform = ::descriptor)
    private fun descriptor(type: Class<*>): String = when (type) {
        java.lang.Void.TYPE -> "V"
        java.lang.Boolean.TYPE -> "Z"
        java.lang.Byte.TYPE -> "B"
        java.lang.Short.TYPE -> "S"
        java.lang.Character.TYPE -> "C"
        java.lang.Integer.TYPE -> "I"
        java.lang.Long.TYPE -> "J"
        java.lang.Float.TYPE -> "F"
        java.lang.Double.TYPE -> "D"
        else -> if (type.isArray) type.name.replace('.', '/') else "L" + type.name.replace('.', '/') + ";"
    }
}
