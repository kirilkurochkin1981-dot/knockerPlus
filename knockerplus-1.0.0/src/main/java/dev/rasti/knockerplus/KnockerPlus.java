package dev.rasti.knockerplus;

import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class KnockerPlus implements ModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("knockerplus");

    @Override
    public void onInitialize() {
        LOG.info("Knocker+ 1.0.0 loaded: autonomous tasks, builder, farms, planner.");
    }
}
