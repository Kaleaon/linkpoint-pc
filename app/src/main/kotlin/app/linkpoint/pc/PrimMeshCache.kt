package app.linkpoint.pc

import app.linkpoint.core.scene.PrimParams

/**
 * Pure-JVM, access-ordered bounded LRU cache for GPU-backed resources
 * (uploaded mesh and sculpt faces) keyed by [K].
 *
 * Mirrors [PrimMeshCache]: [onEvict] runs with the GL context current on the
 * render thread when an entry is replaced, evicted past [maxEntries], or
 * explicitly released via [destroy]. [clear] drops entries silently without
 * invoking [onEvict] for the OpenGL context-rebuild path (`SceneRenderer.init`),
 * where old handles are already invalid.
 */
class BoundedGpuCache<K, V>(
    val maxEntries: Int,
    private val onEvict: (V) -> Unit = {},
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive, got $maxEntries" }
    }

    private val map = LinkedHashMap<K, V>(minOf(maxEntries, 64), 0.75f, true)

    /** Number of entries currently cached. */
    val size: Int get() = map.size

    /** Return the cached value for [key] (marking it most-recently-used), or null. */
    operator fun get(key: K): V? = map[key]

    /**
     * Store [value] for [key] and mark it most-recently-used.
     *
     * If [key] already mapped to a different value, [onEvict] is called on the
     * replaced value. If the cache exceeds [maxEntries], the least-recently-used
     * entry is removed and passed to [onEvict].
     */
    fun put(key: K, value: V): V? {
        val previous = map.put(key, value)
        if (previous != null && previous !== value) {
            onEvict(previous)
        }
        while (map.size > maxEntries) {
            val it = map.entries.iterator()
            val eldestValue = it.next().value
            it.remove()
            onEvict(eldestValue)
        }
        return previous
    }

    /** Convenience operator forwarding to [put]. */
    operator fun set(key: K, value: V) {
        put(key, value)
    }

    /**
     * Return the cached value for [key] (promoting it in LRU order), or compute
     * it via [defaultValue], store it (evicting the eldest entry if over
     * [maxEntries]), and return it.
     */
    fun getOrPut(key: K, defaultValue: () -> V): V {
        map[key]?.let { return it }
        val value = defaultValue()
        put(key, value)
        return value
    }

    /** Drop all entries without invoking [onEvict] (OpenGL context rebuild). */
    fun clear() {
        map.clear()
    }

    /** Invoke [onEvict] for every held entry, then drop all entries. */
    fun destroy() {
        val values = map.values.toList()
        map.clear()
        for (value in values) onEvict(value)
    }
}

/**
 * Pure-JVM, access-ordered bounded LRU cache for uploaded prim face meshes,
 * keyed by [PrimParams].
 *
 * Replaces the old `HashMap` + `if (size > 512) clear()` pattern in
 * `SceneRenderer.primFaces`, which rebuilt every prim twice per frame in dense
 * scenes (where `DEFAULT_DRAWN_OBJECTS` is 1,000 and `frame` runs opaque and
 * transparent object passes) and leaked the dropped VBOs/IBOs.
 *
 * [onEvict] is injected (matching [GpuTextureStore]) so GPU buffer deletion
 * (`deleteMesh`) stays at the GL boundary while the cache logic is tested on
 * the pure JVM without an OpenGL context.
 *
 * Render thread only when wired to GL deletion: [onEvict] runs with the GL
 * context current. [clear] drops entries silently without invoking [onEvict]
 * for the context-rebuild path (`SceneRenderer.init`), where old handles are
 * already invalid. [destroy] invokes [onEvict] on every held value first.
 */
class PrimMeshCache<V>(
    val maxEntries: Int = DEFAULT_CAPACITY,
    private val onEvict: (V) -> Unit = {},
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive, got $maxEntries" }
    }

    private val map = LinkedHashMap<PrimParams, V>(minOf(maxEntries, 64), 0.75f, true)

    /** Number of prim parameter entries currently cached. */
    val size: Int get() = map.size

    /** Return the cached value for [key] (marking it most-recently-used), or null. */
    operator fun get(key: PrimParams): V? = map[key]

    /**
     * Store [value] for [key] and mark it most-recently-used.
     *
     * If [key] already mapped to a different value, [onEvict] is called on the
     * replaced value. If the cache exceeds [maxEntries], the least-recently-used
     * entry is removed and passed to [onEvict].
     */
    fun put(key: PrimParams, value: V): V? {
        val previous = map.put(key, value)
        if (previous != null && previous !== value) {
            onEvict(previous)
        }
        while (map.size > maxEntries) {
            val it = map.entries.iterator()
            val eldestValue = it.next().value
            it.remove()
            onEvict(eldestValue)
        }
        return previous
    }

    /** Convenience operator forwarding to [put]. */
    operator fun set(key: PrimParams, value: V) {
        put(key, value)
    }

    /**
     * Return the cached value for [key] (promoting it in LRU order), or compute
     * it via [defaultValue], store it (evicting the eldest entry if over
     * [maxEntries]), and return it.
     */
    fun getOrPut(key: PrimParams, defaultValue: () -> V): V {
        map[key]?.let { return it }
        val value = defaultValue()
        put(key, value)
        return value
    }

    /** Drop all entries without invoking [onEvict] (OpenGL context rebuild). */
    fun clear() {
        map.clear()
    }

    /** Invoke [onEvict] for every held entry, then drop all entries. */
    fun destroy() {
        val values = map.values.toList()
        map.clear()
        for (value in values) onEvict(value)
    }

    companion object {
        /**
         * Default entry limit: exceeds [PcRenderOptimization.MAX_DRAWN_OBJECTS]
         * (2,500) plus HUD attachments and avatar/tree marker shapes.
         */
        const val DEFAULT_CAPACITY: Int = 3072
    }
}
