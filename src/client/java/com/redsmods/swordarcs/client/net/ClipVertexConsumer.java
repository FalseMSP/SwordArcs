package com.redsmods.swordarcs.client.net;

import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * A {@link VertexConsumer} that clips every incoming vertex against one side
 * of a plane, used to render an entity's model cut in half. The plane lives
 * in the entity's local render space (origin at the entity's feet, +Y up, 1
 * unit = 1 block; model parts are 16 units to a block, the same scale
 * {@code Cube.compile} works in).
 *
 * <p>Model geometry arrives as quads (four {@code addVertex} calls with
 * matching UV/colour state). The clip keeps the vertex <i>count</i> intact:
 * each vertex is projected onto the plane when it falls on the wrong side.
 * Collapsing quad corners onto the plane turns the cut face into a
 * degenerate sliver along the cut line — exactly the "sliced flat" look of
 * a clean bisection — and keeps buffer-format parity (no half-quad state
 * that could crash a strict consumer).
 *
 * <p>The model render path ({@code ModelPart.Cube.compile}) uses the full
 * {@code addVertex(x, y, z, argb, u, v, light, overlay, nx, ny, nz)}
 * default method, whose positions are already pose-transformed — so the
 * clip is applied there (the plane sees final local-space positions) and
 * the position-only {@code addVertex} path gets the same treatment for any
 * other caller.
 */
public class ClipVertexConsumer implements VertexConsumer {

    private final VertexConsumer inner;
    /** Plane normal in local render space; the kept side is the one it points to. */
    private final float nx, ny, nz;
    /** Plane point in local render space. */
    private final float px, py, pz;

    public ClipVertexConsumer(VertexConsumer inner, float nx, float ny, float nz,
            float px, float py, float pz) {
        this.inner = inner;
        this.nx = nx;
        this.ny = ny;
        this.nz = nz;
        this.px = px;
        this.py = py;
        this.pz = pz;
    }

    /** Signed distance of a local-space point from the clip plane. */
    private float dist(float x, float y, float z) {
        return (x - px) * nx + (y - py) * ny + (z - pz) * nz;
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        if (dist(x, y, z) < 0.0f) {
            // Wrong side: pull the vertex onto the plane (clamped through the
            // sliver described above). Distance is along the normal; solving
            // t = -d / (n·n) with |n| == 1 gives the exact projection.
            float d = dist(x, y, z);
            x -= nx * d;
            y -= ny * d;
            z -= nz * d;
        }
        inner.addVertex(x, y, z);
        return this;
    }

    @Override
    public VertexConsumer setColor(int r, int g, int b, int a) {
        inner.setColor(r, g, b, a);
        return this;
    }

    @Override
    public VertexConsumer setColor(int argb) {
        inner.setColor(argb);
        return this;
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        inner.setUv(u, v);
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        inner.setUv1(u, v);
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        inner.setUv2(u, v);
        return this;
    }

    @Override
    public VertexConsumer setUv3(float u, float v) {
        inner.setUv3(u, v);
        return this;
    }

    @Override
    public VertexConsumer setNormal(float x, float y, float z) {
        inner.setNormal(x, y, z);
        return this;
    }

    @Override
    public VertexConsumer setLineWidth(float width) {
        inner.setLineWidth(width);
        return this;
    }

    /**
     * The one call the model render path actually makes: {@code Cube.compile}
     * uses this full default method (pose-transformed position + argb + uv +
     * light + overlay + normal in a single call). Positions here are already
     * in local render space — clip, then forward with the (possibly)
     * projected position.
     */
    @Override
    public void addVertex(float x, float y, float z, int argb,
            float u, float v, int light, int overlay,
            float nx, float ny, float nz) {
        if (dist(x, y, z) < 0.0f) {
            float d = dist(x, y, z);
            x -= this.nx * d;
            y -= this.ny * d;
            z -= this.nz * d;
        }
        inner.addVertex(x, y, z, argb, u, v, light, overlay, nx, ny, nz);
    }
}
