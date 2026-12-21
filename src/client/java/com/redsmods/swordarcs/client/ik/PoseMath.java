package com.redsmods.swordarcs.client.ik;

import java.util.List;

public final class PoseMath {

    public interface PoseCarrier {
        IKVec3 pivotUnits();

        double xRot();

        double yRot();

        double zRot();

        IKVec3 scale();

        void setEuler(double zRot, double yRot, double xRot);

        default void setPivot(IKVec3 units) {}
    }

    private PoseMath() {}

    public record EdgeRoll(IKVec3 edgeLocal, IKVec3 edgeAimModel, double maxRollRad, RollState state) {
        public EdgeRoll {
            java.util.Objects.requireNonNull(edgeLocal, "edgeLocal");
            java.util.Objects.requireNonNull(edgeAimModel, "edgeAimModel");
        }

        public EdgeRoll withoutState() {
            return new EdgeRoll(edgeLocal, edgeAimModel, maxRollRad, null);
        }
    }

    public static final class RollState {
        double prevRad = Double.NaN;

        public void reset() { prevRad = Double.NaN; }
    }

    public static double wrapPi(double a) {
        double r = (a + Math.PI) % (2.0 * Math.PI);
        if (r <= 0.0) r += 2.0 * Math.PI;
        return r - Math.PI;
    }

    public static final class WristControl {
        private final IKVec3 swordTipLocal;
        private final IKVec3 edgeLocal;
        private final IKVec3 edgeAimModel;
        private final double coneRad;
        private final double maxRollRad;
        private final double residualRollRad;
        private final RollState state;
        private final boolean stateFrozen;

        public WristControl(IKVec3 swordTipLocal, IKVec3 edgeLocal, IKVec3 edgeAimModel,
                            double coneRad, double maxRollRad, RollState state) {
            this(swordTipLocal, edgeLocal, edgeAimModel, coneRad, maxRollRad, maxRollRad, state);
        }

        public WristControl(IKVec3 swordTipLocal, IKVec3 edgeLocal, IKVec3 edgeAimModel,
                            double coneRad, double maxRollRad, double residualRollRad, RollState state) {
            this(swordTipLocal, edgeLocal, edgeAimModel, coneRad, maxRollRad,
                    residualRollRad, state, false);
        }

        private WristControl(IKVec3 swordTipLocal, IKVec3 edgeLocal, IKVec3 edgeAimModel,
                             double coneRad, double maxRollRad, double residualRollRad,
                             RollState state, boolean stateFrozen) {
            this.swordTipLocal = swordTipLocal;
            this.edgeLocal = edgeLocal;
            this.edgeAimModel = edgeAimModel;
            this.coneRad = coneRad;
            this.maxRollRad = maxRollRad;
            this.residualRollRad = residualRollRad;
            this.state = state;
            this.stateFrozen = stateFrozen;
        }

        static WristControl legacy(EdgeRoll roll) {
            return new WristControl(null, roll.edgeLocal(),
                    roll.edgeAimModel(), 0.0, roll.maxRollRad(), roll.state());
        }

        public WristControl withoutState() {
            return new WristControl(swordTipLocal, edgeLocal, edgeAimModel,
                    coneRad, maxRollRad, residualRollRad, state, true);
        }

        IKVec3 swordTipLocal() { return swordTipLocal; }
        IKVec3 edgeLocal() { return edgeLocal; }
        IKVec3 edgeAimModel() { return edgeAimModel; }
        double coneRad() { return coneRad; }
        double maxRollRad() { return maxRollRad; }
        double residualRollRad() { return residualRollRad; }
        RollState state() { return state; }
        boolean stateFrozen() { return stateFrozen; }
    }

    public static double rollDemand(IKVec3 eCur, IKVec3 eAim, IKVec3 bone,
                                    double maxRollRad, RollState state) {
        eCur = eCur.normalized();
        eAim = eAim.normalized();
        double cos = Math.max(-1.0, Math.min(1.0, eCur.dot(eAim)));
        double phi = Math.acos(cos);
        if (eCur.cross(eAim).dot(bone) < 0.0) phi = -phi;
        if (state != null && !Double.isNaN(state.prevRad)) {
            phi = state.prevRad + wrapPi(phi - state.prevRad);
        }
        phi = Math.max(-maxRollRad, Math.min(maxRollRad, phi));
        if (state != null) state.prevRad = phi;
        return phi;
    }

    public static IKVec3[] billboardAxes(IKVec3 camToTarget, IKVec3 upHint) {
        IKVec3 dir = camToTarget.normalized();
        IKVec3 up = upHint.lengthSqr() > 1.0e-12 ? upHint.normalized() : IKVec3.UNIT_Y;
        IKVec3 right = up.cross(dir);
        if (right.lengthSqr() < 1.0e-6) right = up.cross(IKVec3.UNIT_X);
        if (right.lengthSqr() < 1.0e-6) right = IKVec3.UNIT_X;
        right = right.normalized();
        IKVec3 upOut = dir.cross(right).normalized();
        return new IKVec3[]{right, upOut};
    }

    public static void applyChain(PoseCarrier rootPart, List<PoseCarrier> chainParts,
                                  IKVec3[] solvedJoints, IKVec3 tipLocalUnits,
                                  double blend, IKQuat[] lastAppliedOut) {

        applyChain(rootPart, chainParts, solvedJoints, tipLocalUnits, blend, lastAppliedOut, (WristControl) null);
    }

    public static void applyChain(PoseCarrier rootPart, List<PoseCarrier> chainParts,
                                  IKVec3[] solvedJoints, IKVec3 tipLocalUnits,
                                  double blend, IKQuat[] lastAppliedOut, EdgeRoll roll) {
        applyChain(rootPart, chainParts, solvedJoints, tipLocalUnits, blend, lastAppliedOut,
                roll == null ? null : WristControl.legacy(roll));
    }

    public static void applyChain(PoseCarrier rootPart, List<PoseCarrier> chainParts,
                                  IKVec3[] solvedJoints, IKVec3 tipLocalUnits,
                                  double blend, IKQuat[] lastAppliedOut, WristControl wrist) {
        if (rootPart == null || chainParts == null || chainParts.isEmpty()) return;
        if (solvedJoints == null || solvedJoints.length != chainParts.size() + 2)
            throw new IllegalArgumentException("solvedJoints must be IKVec3[" + (chainParts.size() + 2) + "]");

        IKMat acc = localMatrix(rootPart.pivotUnits(),
                IKQuat.fromEulerZYX(rootPart.zRot(), rootPart.yRot(), rootPart.xRot()),
                rootPart.scale());

        double b = Math.max(0.0, Math.min(1.0, blend));

        for (int i = 0; i < chainParts.size(); i++) {
            PoseCarrier part = chainParts.get(i);
            IKVec3 scale = part.scale();
            IKQuat current = IKQuat.fromEulerZYX(part.zRot(), part.yRot(), part.xRot());

            IKQuat aimSource = current;
            if (b > 0.0 && lastAppliedOut != null && i < lastAppliedOut.length
                    && lastAppliedOut[i] != null) {
                aimSource = lastAppliedOut[i];
            }

            IKVec3 g = (i < chainParts.size() - 1
                    ? chainParts.get(i + 1).pivotUnits()
                    : tipLocalUnits).mul(1.0 / 16.0);

            IKQuat target = aimSource;
            IKVec3 currentDir = aimSource.rotate(IKMat.scale(scale.x, scale.y, scale.z).transformDir(g));
            IKVec3 desiredDir = solvedJoints[i + 2].sub(solvedJoints[i + 1]);
            if (currentDir.lengthSqr() > 1.0e-16 && desiredDir.lengthSqr() > 1.0e-16) {
                IKVec3 desiredParentFrame = acc.inverted().transformDir(desiredDir);
                target = IKQuat.rotationTo(currentDir, desiredParentFrame).mul(aimSource);

                if (wrist != null && i == chainParts.size() - 1) {
                    IKVec3 boneDir = desiredParentFrame.normalized();
                    IKVec3 probeLocal = IKMat.scale(scale.x, scale.y, scale.z).transformDir(
                            wrist.swordTipLocal() != null ? wrist.swordTipLocal() : wrist.edgeLocal());
                    IKVec3 canonicalProbe = IKQuat.rotationTo(IKVec3.UNIT_Y, boneDir).rotate(probeLocal);
                    IKVec3 aimedProbe = target.rotate(probeLocal);
                    IKVec3 canonicalProj = canonicalProbe.rejectFrom(boneDir);
                    IKVec3 aimedProj = aimedProbe.rejectFrom(boneDir);
                    IKVec3 refProj = acc.inverted().transformDir(wrist.edgeAimModel()).rejectFrom(boneDir);

                    double phiTotal = 0.0;
                    if (refProj.lengthSqr() > 1.0e-8 && canonicalProj.lengthSqr() > 1.0e-8) {

                        boolean frozen = wrist.stateFrozen() && wrist.state() != null;
                        double savedPrev = frozen ? wrist.state().prevRad : Double.NaN;
                        phiTotal = rollDemand(canonicalProj, refProj, boneDir, wrist.maxRollRad(), wrist.state());
                        if (frozen) {
                            wrist.state().prevRad = savedPrev;
                        }
                    } else if (wrist.state() != null && !Double.isNaN(wrist.state().prevRad)) {
                        phiTotal = wrist.state().prevRad;
                    }

                    if (canonicalProj.lengthSqr() > 1.0e-8 && aimedProj.lengthSqr() > 1.0e-8) {
                        double phiCarried = rollDemand(canonicalProj, aimedProj, boneDir, Math.PI, null);
                        double phiDelta = wrapPi(phiTotal - phiCarried);
                        if (Math.abs(phiDelta) > 1.0e-9) {
                            target = IKQuat.fromAxisAngle(boneDir, phiDelta).mul(target);
                        }
                    }

                    if (wrist.swordTipLocal() != null) {

                        IKVec3 intended = IKQuat.fromAxisAngle(boneDir, phiTotal).rotate(canonicalProbe);
                        IKVec3 finalProbe = target.rotate(probeLocal);
                        IKVec3 axis = finalProbe.cross(intended);
                        double sinA = axis.length();
                        double ang = Math.atan2(sinA, finalProbe.dot(intended));
                        if (ang > wrist.coneRad() && sinA > 1.0e-12) {
                            target = IKQuat.fromAxisAngle(axis.mul(1.0 / sinA), ang - wrist.coneRad()).mul(target);
                        }

                        if (wrist.residualRollRad() > 0.0) {
                            IKVec3 swordAxis = target.rotate(probeLocal).normalized();
                            IKVec3 eCur = target.rotate(
                                    IKMat.scale(scale.x, scale.y, scale.z).transformDir(wrist.edgeLocal()))
                                    .rejectFrom(swordAxis);
                            IKVec3 eAim = acc.inverted().transformDir(wrist.edgeAimModel()).rejectFrom(swordAxis);
                            if (eCur.lengthSqr() > 1.0e-8 && eAim.lengthSqr() > 1.0e-8) {
                                double psi = rollDemand(eCur, eAim, swordAxis, wrist.residualRollRad(), null);
                                if (Math.abs(psi) > 1.0e-9) {
                                    target = IKQuat.fromAxisAngle(swordAxis, psi).mul(target);
                                }
                            }
                        }
                    }
                }
            }

            IKQuat applied = b >= 0.999 ? target : current.slerp(target, b);

            double[] euler = applied.toEulerZYX();
            part.setEuler(euler[0], euler[1], euler[2]);
            if (lastAppliedOut != null && i < lastAppliedOut.length) lastAppliedOut[i] = applied;

            acc = acc.compose(localMatrix(part.pivotUnits(), applied, scale));
        }
    }

    public static IKQuat wristAimCorrection(IKMat stackFromView, IKVec3 tipDir, IKVec3 desiredDirView) {
        IKVec3 desiredStack = stackFromView.inverted().transformDir(desiredDirView);
        return IKQuat.rotationTo(tipDir, desiredStack);
    }

    public static IKVec3 edgeAimReference(IKVec3 sweepDir, IKVec3 pointDir, IKVec3 aimAxis) {
        IKVec3 a = aimAxis.normalized();
        IKVec3 ep = sweepDir.rejectFrom(a);
        IKVec3 eb = pointDir.rejectFrom(a);
        double lEp = ep.length(), lEb = eb.length();
        if (lEp < 1.0e-6 && lEb < 1.0e-6) return null;
        double w = smoothstep(lEp, 0.05, 0.45);
        IKVec3 mix = IKVec3.ZERO;
        if (lEp > 1.0e-6) mix = mix.add(ep.mul(w / lEp));
        if (lEb > 1.0e-6) mix = mix.add(eb.mul((1.0 - w) / lEb));
        return mix.lengthSqr() < 1.0e-12 ? null : mix.normalized();
    }

    public static IKQuat wristFrameCorrection(IKVec3 tipDir, IKVec3 edgeDir, IKVec3 aimDir,
                                              IKVec3 edgeAim, double maxAxisRad, double maxRollRad,
                                              RollState state) {
        IKVec3 aim = aimDir.normalized();
        IKQuat axis = clampRotation(IKQuat.rotationTo(tipDir, aim), maxAxisRad);
        IKVec3 bone = axis.rotate(tipDir);
        if (bone.lengthSqr() < 1.0e-12) return axis;
        bone = bone.normalized();
        IKVec3 eCur = axis.rotate(edgeDir).rejectFrom(bone);
        IKVec3 eAim = edgeAim.rejectFrom(bone);
        if (eCur.lengthSqr() < 1.0e-8 || eAim.lengthSqr() < 1.0e-8) return axis;
        double phi = rollDemand(eCur, eAim, bone, maxRollRad, state);
        if (Math.abs(phi) < 1.0e-9) return axis;
        return IKQuat.fromAxisAngle(bone, phi).mul(axis);
    }

    private static double smoothstep(double x, double a, double b) {
        double t = Math.max(0.0, Math.min(1.0, (x - a) / (b - a)));
        return t * t * (3.0 - 2.0 * t);
    }

    public static IKQuat viewFromAngles(float yawDeg, float pitchDeg) {
        double y = Math.toRadians(yawDeg) - Math.PI;
        double p = Math.toRadians(pitchDeg);
        return IKQuat.fromAxisAngle(IKVec3.of(1, 0, 0), p).mul(IKQuat.rotationY(y));
    }

    public static IKQuat clampRotation(IKQuat q, double maxAngleRad) {
        double w = Math.abs(q.w);
        if (w > 1.0) w = 1.0;
        double angle = 2.0 * Math.acos(w);
        if (angle <= maxAngleRad || angle < 1.0e-9) return q;
        return IKQuat.IDENTITY.slerp(q, maxAngleRad / angle).normalized();
    }

    public static IKMat bodyTwistDelta(IKVec3 pivotUnits, IKVec3 scale,
                                       double zRot, double yRot, double xRot, double addYRad) {
        IKMat base = localMatrix(pivotUnits, IKQuat.fromEulerZYX(zRot, yRot, xRot), scale);
        IKMat twisted = localMatrix(pivotUnits, IKQuat.fromEulerZYX(zRot, yRot + addYRad, xRot), scale);
        return twisted.compose(base.inverted());
    }

    private static IKMat localMatrix(IKVec3 pivotUnits, IKQuat rot, IKVec3 scale) {
        return IKMat.translation(pivotUnits.mul(1.0 / 16.0))
                .compose(IKMat.rotation(rot))
                .compose(IKMat.scale(scale.x, scale.y, scale.z));
    }
}
