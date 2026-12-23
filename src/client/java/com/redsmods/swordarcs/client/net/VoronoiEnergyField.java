package com.redsmods.swordarcs.client.net;

public final class VoronoiEnergyField {
    private VoronoiEnergyField() {}

    /** Edge length of one Voronoi cell, in blocks. */
    public static final double CELL_SIZE = 0.45;
    static final double GAP_SPAN = 0.33;

    /** How far the whole cell lattice drifts per second, along a fixed diagonal. */
    private static final double DRIFT_SPEED = 0.5;
    private static final double DRIFT_X = 0.58, DRIFT_Y = 0.58, DRIFT_Z = 0.58;
    private static final double JITTER = 0.30;

    public static double energy(double x, double y, double z, double t) {
        double sx = x + DRIFT_X * DRIFT_SPEED * t;
        double sy = y + DRIFT_Y * DRIFT_SPEED * t;
        double sz = z + DRIFT_Z * DRIFT_SPEED * t;

        double inv = 1.0 / CELL_SIZE;
        double gx = Math.floor(sx * inv);
        double gy = Math.floor(sy * inv);
        double gz = Math.floor(sz * inv);

        double f1 = Double.POSITIVE_INFINITY, f2 = f1;
        for (int cz = -2; cz <= 2; cz++) {
            for (int cy = -2; cy <= 2; cy++) {
                for (int cx = -2; cx <= 2; cx++) {
                    double px = (gx + cx) + 0.5 + jitter(gx + cx, gy + cy, gz + cz, 0);
                    double py = (gy + cy) + 0.5 + jitter(gx + cx, gy + cy, gz + cz, 1);
                    double pz = (gz + cz) + 0.5 + jitter(gx + cx, gy + cy, gz + cz, 2);
                    double dx = sx * inv - px, dy = sy * inv - py, dz = sz * inv - pz;
                    // Distances in cell units so the normaliser is cell-sized.
                    double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (d < f1) { f2 = f1; f1 = d; }
                    else if (d < f2) { f2 = d; }
                }
            }
        }
        double gap = (f2 - f1) * CELL_SIZE; // back to blocks
        double v = 1.0 - gap / GAP_SPAN;    // gap 0 (boundary) -> 0; gap SPAN -> 1
        return v < 0.0 ? 0.0 : (v > 1.0 ? 1.0 : v);
    }

    private static double jitter(double cellX, double cellY, double cellZ, int lane) {
        long h = 0x9E3779B97F4A7C15L;
        h = 31L * h + Double.doubleToLongBits(cellX);
        h = 31L * h + Double.doubleToLongBits(cellY);
        h = 31L * h + Double.doubleToLongBits(cellZ);
        h = 31L * h + lane;
        h ^= h >>> 33; h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33; h *= 0xc4ceb9fe1a85ec53L;
        h ^= h >>> 33;
        double unit = ((h >>> 11) * (1.0 / (1L << 53))); // [0,1)
        return (unit * 2.0 - 1.0) * JITTER;
    }
}
