package com.redsmods.swordarcs.client.ik;

@FunctionalInterface
public interface IKSolver {
    void solve(IKChain chain, IKVec3 target, IKVec3 pole, IKVec3[] out);
}
