package app.linkpoint.pc

import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PrimMesh

/**
 * Killer Frost water prims — mesh/sculpt prim supply (mirror cycle 106,
 * Android 3b0b7c70 "feat(app): Killer Frost water prims — mesh/sculpt prim
 * supply (LlMesh→PrimMesh)").
 *
 * Bridge-local port of the trunk's `PrimMesh.triangulated()` (core
 * `PrimVolume.kt:52-85`). It lives here, not in base, because `PrimMesh`
 * is a base type and this goal does not touch base-seed (Session 2 flag;
 * U-67 in flight there) — when the base lands its own `triangulated()`,
 * this object deletes in favour of it.
 *
 * One [MeshFace] per triangle, each with a fresh sequential faceIndex
 * and indices (0, 1, 2). The mesh/sculpt supply needs this: one [LlMesh]
 * submesh face — and [Sculpt.build]'s single grid face even more so —
 * spans the whole shape, so a per-face mean normal is meaningless
 * there; the triangle is the unit whose normal points up or not
 * (water-prims-format.md §4). The sequential indices are triangle ids,
 * NOT the source SL face numbers — [WaterPrimRender] treats them as the
 * surface units, and nothing downstream reads them as SL faces (face-0
 * colour comes from the [TextureEntry], hiding is by localId). Skin
 * joints/weights are dropped: a water plan is computed on the bind pose,
 * and rigged water is out of scope. Triangles with an out-of-range index
 * are dropped (the decoders already filter, this is defence in depth);
 * degenerate (zero-area) triangles are kept — they contribute no area to
 * a footprint and their vertices are real mesh vertices.
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC; no Filament entity
 * exists for a water prim yet, so nothing on screen changes from this
 * file alone.
 */
object PcWaterPrimMesh {
    fun triangulated(mesh: PrimMesh): PrimMesh {
        val out = ArrayList<MeshFace>()
        var next = 0
        for (face in mesh.faces) {
            val idx = if (face.indices.isNotEmpty()) face.indices else IntArray(face.vertexCount) { it }
            var i = 0
            while (i + 2 < idx.size) {
                val a = idx[i]; val b = idx[i + 1]; val c = idx[i + 2]
                if (a in 0 until face.vertexCount && b in 0 until face.vertexCount && c in 0 until face.vertexCount) {
                    out += MeshFace(
                        next++,
                        floatArrayOf(
                            face.positions[a * 3], face.positions[a * 3 + 1], face.positions[a * 3 + 2],
                            face.positions[b * 3], face.positions[b * 3 + 1], face.positions[b * 3 + 2],
                            face.positions[c * 3], face.positions[c * 3 + 1], face.positions[c * 3 + 2],
                        ),
                        floatArrayOf(
                            face.normals[a * 3], face.normals[a * 3 + 1], face.normals[a * 3 + 2],
                            face.normals[b * 3], face.normals[b * 3 + 1], face.normals[b * 3 + 2],
                            face.normals[c * 3], face.normals[c * 3 + 1], face.normals[c * 3 + 2],
                        ),
                        floatArrayOf(
                            face.uvs[a * 2], face.uvs[a * 2 + 1],
                            face.uvs[b * 2], face.uvs[b * 2 + 1],
                            face.uvs[c * 2], face.uvs[c * 2 + 1],
                        ),
                        intArrayOf(0, 1, 2),
                    )
                }
                i += 3
            }
        }
        return PrimMesh(out)
    }
}
