package com.redsmods.swordarcs.client.ik;

@FunctionalInterface
public interface IKTarget {
    IKVec3 get(float partialTick);
}
