package io.github.xulanchu.liquidExperiment;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * Settings-side half of the v0.0.34 Meituan config channel (see
 * {@link MeituanConfigChannel}): Meituan broadcasts a request on
 * every main-interface resume, this manifest receiver answers
 * with the current switch values addressed to Meituan's package.
 * Plain flags only, same trust level as the exported read-only
 * ConfigProvider.
 */
public class MeituanConfigReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(
                    GlassConfig.UI_PREFS, 0);
            Intent reply = new Intent(MeituanConfigChannel.ACTION_CONFIG);
            reply.setPackage("com.sankuai.meituan");
            reply.putExtra("hideXiaotuan",
                    p.getBoolean("meituanHideXiaotuanTab", false));
            reply.putExtra("hideCart",
                    p.getBoolean("meituanHideCartTab", true));
            reply.putExtra("enabled",
                    p.getBoolean("meituanEnabled", true));
            reply.putExtra("masterEnabled",
                    p.getBoolean("masterEnabled", true));
            ctx.sendBroadcast(reply);
        } catch (Throwable ignored) {
        }
    }
}
