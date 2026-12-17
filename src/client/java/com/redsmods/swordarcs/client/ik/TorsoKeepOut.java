package com.redsmods.swordarcs.client.ik;

public final class TorsoKeepOut {

    private TorsoKeepOut() {}

    public static IKVec3 keepOut(IKVec3 shoulder, IKVec3 target,
                                 double handFrac, double clearanceBlocks) {
        if (clearanceBlocks <= 0.0) return target;
        double hx = 0.25 + clearanceBlocks;
        double hz = 0.125 + clearanceBlocks;
        double yLo = -clearanceBlocks, yHi = 0.75 + clearanceBlocks;
        double f = Math.max(0.0, Math.min(1.0, handFrac));

        double side = shoulder.x >= 0.0 ? 1.0 : -1.0;
        IKVec3 cur = target;
        for (int i = 0; i < 20; i++) {
            IKVec3 hand = shoulder.add(cur.sub(shoulder).mul(f));
            double worst = depthInPrism(hand, hx, hz, yLo, yHi);
            double worstT = f;
            double dTip = depthInPrism(cur, hx, hz, yLo, yHi);
            if (dTip > worst) { worst = dTip; worstT = 1.0; }
            for (int k = 0; k <= 12; k++) {
                double t = 0.3 + 0.7 * k / 12.0;
                IKVec3 p = shoulder.add(cur.sub(shoulder).mul(t));

                double d = depthInPrism(p, hx, hz, 0.0, 0.75);
                if (d > worst) { worst = d; worstT = t; }
            }
            if (worst <= 0.0) return cur;
            double r = Math.sqrt(cur.x * cur.x + cur.z * cur.z);
            if (r < 1.0e-4) {
                cur = IKVec3.of(side * 0.05, cur.y, 0.0);
                continue;
            }
            double rBox = radialBoundary(hx, hz, cur.x / r, cur.z / r);

            double floor = Math.max(r, rBox + clearanceBlocks);
            double rNext = floor + worst / Math.max(worstT, 0.3) + 0.02 * i;
            cur = IKVec3.of(cur.x / r * rNext, cur.y, cur.z / r * rNext);
        }
        return cur;
    }

    private static double depthInPrism(IKVec3 p, double hx, double hz, double yLo, double yHi) {
        if (Math.abs(p.x) > hx || Math.abs(p.z) > hz || p.y < yLo || p.y > yHi) return 0.0;
        return Math.min(Math.min(hx - Math.abs(p.x), hz - Math.abs(p.z)),
                Math.min(p.y - yLo, yHi - p.y));
    }

    private static double radialBoundary(double hx, double hz, double cos, double sin) {
        double tx = Math.abs(cos) > 1.0e-6 ? hx / Math.abs(cos) : Double.POSITIVE_INFINITY;
        double tz = Math.abs(sin) > 1.0e-6 ? hz / Math.abs(sin) : Double.POSITIVE_INFINITY;
        return Math.min(tx, tz);
    }
}
