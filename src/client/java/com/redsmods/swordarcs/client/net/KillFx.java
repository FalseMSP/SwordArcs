package com.redsmods.swordarcs.client.net;

import com.redsmods.swordarcs.client.SwordArcsClient;
import com.redsmods.swordarcs.net.SwordArcsNet;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

/**
 * Client side of the killing payout. The server only sends
 * {@link SwordArcsNet.KillVfx} for a deferred debt that actually killed its
 * victim (checked after the payout hit ran, so armor, absorption and totems
 * are already accounted for). The burst itself is the special kill VFX; the
 * deep kill-impact sound is played by the server for everyone in range, so
 * this receiver stays purely visual and never doubles it.
 */
public final class KillFx {

    private KillFx() {}

    public static void init() {
        ClientPlayNetworking.registerGlobalReceiver(SwordArcsNet.KillVfx.TYPE, (payload, context) -> {
            // Single receiver for the whole kill VFX chain: the legacy burst
            // plus, when the packet carries a real cut plane, the bisection
            // halves. BisectVfx must NOT register its own receiver — two
            // global receivers on the same TYPE each fire, doubling the
            // burst.
            BisectVfx.onKillVfx(payload);
        });
    }
}
